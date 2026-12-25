// SelectThread scheduler, OSWakeupThread and the OSMutex primitives.

#include <algorithm>
#include <cstdint>
#include <iostream>

#include "timebase_contract.h"
#include "det_clock.h"
#include "abi_bridge.h"
#include "memory.h"
#include "hle_stubs.h"
#include "ppc_runtime.h"
#include "fiber_manager.h"
#include "runtime_log.h"
#include "os_internal.h"

#include <array>
#include <chrono>
#include <cstdlib>
#include <string>

namespace {
void LinkMutexToThread(uint32_t threadPtr, uint32_t mutexPtr)
{
    const uint32_t tail = ::Memory::Read32(threadPtr + kThreadMutexTailOffset);
    if (tail == 0) {
        ::Memory::Write32(threadPtr + kThreadMutexQueueOffset, mutexPtr);
    } else {
        ::Memory::Write32(tail + kMutexThreadNextOffset, mutexPtr);
    }

    ::Memory::Write32(mutexPtr + kMutexThreadPrevOffset, tail);
    ::Memory::Write32(mutexPtr + kMutexThreadNextOffset, 0);
    ::Memory::Write32(threadPtr + kThreadMutexTailOffset, mutexPtr);
}

void UnlinkMutexFromThread(uint32_t threadPtr, uint32_t mutexPtr)
{
    UnlinkGuestListNode(mutexPtr, kMutexThreadNextOffset, kMutexThreadPrevOffset,
                        threadPtr + kThreadMutexQueueOffset, threadPtr + kThreadMutexTailOffset);
}

// Tail-enqueue `thread` on the run queue for `priority` and record which queue
// it is linked into. Marking the priority pending is a separate step because
// OSWakeupThread runs its fiber bookkeeping between the two.
void LinkThreadOnRunQueue(uint32_t thread, int32_t priority)
{
    const uint32_t queueEntry = kThreadQueueArrayAddr + static_cast<uint32_t>(priority) * 8u;
    const uint32_t tail = ::Memory::Read32(queueEntry + 4u);
    if (tail == 0) {
        ::Memory::Write32(queueEntry, thread);
    } else {
        ::Memory::Write32(tail + kThreadNextOffset, thread);
    }
    ::Memory::Write32(thread + kThreadPrevOffset, tail);
    ::Memory::Write32(thread + kThreadNextOffset, 0);
    ::Memory::Write32(queueEntry + 4u, thread);
    ::Memory::Write32(thread + kThreadQueueOffset, queueEntry);
}

// Publish `priority` in the scheduler pending mask and request a reschedule.
void MarkRunQueuePending(int32_t priority)
{
    const uint32_t pending = ::Memory::Read32(kSchedulerPendingFlagAddr);
    ::Memory::Write32(kSchedulerPendingFlagAddr, pending | (1u << (31 - priority)));
    ::Memory::Write32(kSchedulerReschedCounterAddr, 1);
}

// Pop `head` off the front of the thread queue whose head/tail slots are
// `queueAddr`/`queueAddr + 4`, returning the new head.
uint32_t PopThreadQueueHead(uint32_t queueAddr, uint32_t head)
{
    const uint32_t next = ::Memory::Read32(head + kThreadNextOffset);
    if (next == 0) {
        ::Memory::Write32(queueAddr + 4u, 0);
    } else {
        ::Memory::Write32(next + kThreadPrevOffset, 0);
    }
    ::Memory::Write32(queueAddr, next);
    return next;
}

void PromoteThreadPriority(uint32_t threadPtr, int32_t priority)
{
    while (threadPtr != 0) {
        if (static_cast<int32_t>(::Memory::Read32(threadPtr + kThreadSuspendOffset)) > 0) {
            return;
        }

        const int32_t currentPriority =
            static_cast<int32_t>(::Memory::Read32(threadPtr + kThreadPriorityOffset));
        if (currentPriority <= priority) {
            return;
        }

        threadPtr = SetThreadEffectivePriority(threadPtr, priority);
    }
}
} // namespace

extern "C" void OSWakeupThread_HLE_801aaaa4(CpuContext* ctx);
extern "C" void OSSleepThread_HLE_801aa9b8(CpuContext* ctx);

// Deterministic idle (det_clock.h): deliver everything due at the current virtual instant, in a
// fixed order, and if that made no thread runnable, wait for real time to reach the next event and
// move the timeline there. Every device therefore wakes its threads at the same points.
static void DeterministicIdleStep(CpuContext* cpu)
{
    ProcessSleepTimers(cpu);
    Audio_HLE_Poll(cpu);
    if (::Memory::Read32(kSchedulerPendingFlagAddr) != 0) {
        return;
    }
    VI_HLE_PollRetrace(cpu);
    ProcessAlarmQueue(cpu, 8);
    if (::Memory::Read32(kSchedulerPendingFlagAddr) != 0) {
        return;
    }

    const uint64_t now = DetClock::Now();
    uint64_t next = std::min({VI_HLE_DetNextRetraceTicks(), Audio_HLE_DetNextEventTicks(), NextSleepTimerTicks(),
                              NextAlarmTicks()});
    // Before VIInit nothing may be scheduled yet: creep forward a millisecond at a time. An event
    // that is due but could not be delivered this pass still moves time on by a tick.
    constexpr uint64_t kMaxStep = TimeBaseContract::kTicksPerSecond / 1000;
    if (next == DetClock::kNever) {
        next = now + kMaxStep;
    } else if (next <= now) {
        next = now + 1;
    }
    DetClock::PaceTo(next);
    DetClock::AdvanceTo(next);
}

// BASARA_LOG_FPS: time in each step of the idle loop (sleep timers, audio, retrace, fiber timers,
// alarms, waiting) and the number of passes; the scheduler's thread only.
static std::array<uint64_t, 7> g_idleStepNanos{};
void OS_HLE_TakeIdleSteps(uint64_t* out) {
    for (size_t i = 0; i < g_idleStepNanos.size(); ++i) out[i] = g_idleStepNanos[i];
    g_idleStepNanos.fill(0);
}

static void TryInvokeSwitchCallback(uint32_t oldCtx, uint32_t newCtx, CpuContext* cpu)
{
    try {
        const uint32_t callbackAddr = ::Memory::Read32(kSwitchThreadCallbackPtrAddr);
        if (callbackAddr == 0) {
            return;
        }

        if (TranslatedFunctionRegistry::FindByAddressPtr(callbackAddr)) {
            CpuContext* ctx = cpu ? cpu : &GetPersistentCpuContext();
            ctx->gpr[3] = oldCtx;
            ctx->gpr[4] = newCtx;
            InvokeIndirectCpu(callbackAddr, ctx);
            return;
        }

        RT_LOG(RT_TAG_OS) << "__OSThreadInit: switchThreadCallback 0x" << std::hex << callbackAddr
                  << std::dec << " not registered; skipping" << std::endl;
    } catch (const ::Memory::AccessViolation& e) {
        RT_LOG(RT_TAG_OS) << "__OSThreadInit: failed to read callback pointer (0x" << std::hex
                  << e.address() << std::dec << ")" << std::endl;
    }
}

// Forward declare for SelectThread to use
extern "C" void OS__SetCurrentContext_801a1e70(uint32_t contextAddr);
extern "C" void func_805BB410(CpuContext* ctx);

// ============================================================================
// SelectThread HLE - Thread Scheduler (Fiber-Aware)
// Address: 0x801B4EA0. Picks the next runnable thread; switches via Windows
// Fibers instead of blocking InvokeIndirectJump.
// ============================================================================

namespace {
// Switches SelectThread made to another thread: preemption (below) tells its own by this.
std::atomic<uint64_t> g_schedulerSwitches{0};
// Host time the guest thread that hit a safe point spent away while a higher-priority one ran
// (PreemptNow): the AX callback's time a frame left it out (audio.cpp, BASARA_LOG_FPS).
std::atomic<uint64_t> g_preemptAwayNanos{0};

// Utage: RunQueueBits from the RunQueue heads (see tools/u_manual.py).
void ResyncRunQueueBits()
{
    uint32_t bits = 0;
    for (uint32_t q = 0; q < 32u; ++q) {
        if (::Memory::Read32(kThreadQueueArrayAddr + q * 8u) != 0) {
            bits |= 1u << (31u - q);
        }
    }
    const uint32_t old = ::Memory::Read32(kSchedulerPendingFlagAddr);
    if (bits != old) {
        static uint32_t s_reports = 0;
        if (s_reports < 20) {
            ++s_reports;
            RT_LOGF(RT_TAG_OS, "SelectThread: RunQueueBits 0x%08X -> 0x%08X (from the queue heads)\n", old, bits);
        }
        ::Memory::Write32(kSchedulerPendingFlagAddr, bits);
    }
}
} // namespace

extern "C" void SelectThread_801a9c08(CpuContext* ctx)
{
    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    const uint32_t forceSwitch = cpu->gpr[3];

    ProcessSleepTimers(cpu);
    ResyncRunQueueBits();

    // Read scheduler state
    const uint32_t idleFlag = ::Memory::Read32(kSchedulerIdleFlagAddr);
    if (idleFlag >= 1) {
        // Scheduler is idle/disabled, return 0
        cpu->gpr[3] = 0;
        return;
    }

    // Get current context
    const uint32_t currentContext = ::Memory::Read32(kOSCurrentContextAddr);
    const uint32_t runningContext = ::Memory::Read32(kOSRunningContextAddr);
    
    // Early exit if no thread system is initialized yet
        // (both current and running contexts are 0)
        if (currentContext == 0 && runningContext == 0) {
            cpu->gpr[3] = 0;
            return;
        }

    if (currentContext != runningContext) {
        // Not in the running thread's context, return 0
        cpu->gpr[3] = 0;
        return;
    }

    // Check if we have a running thread
    if (runningContext != 0) {
        // Read thread state at offset 0x2C8 (state field)
        const uint16_t threadState = ::Memory::Read16(runningContext + 0x2C8u);
        
        if (threadState == 2) { // RUNNING state
            // Check if we need to reschedule
            const uint32_t reschedPending = ::Memory::Read32(kSchedulerPendingFlagAddr);
            
            if (forceSwitch == 0) {
                // Get thread priority from offset 0x2D0
                const int32_t threadPriority = static_cast<int32_t>(::Memory::Read32(runningContext + 0x2D0u));
                
                // countLeadingZeros equivalent - find highest priority pending
                uint32_t pendingClz = 32;
                if (reschedPending != 0) {
                    pendingClz = PPC_Cntlzw(reschedPending);
                }
                
                if (threadPriority <= static_cast<int32_t>(pendingClz)) {
                    // Current thread has higher or equal priority, don't switch
                    cpu->gpr[3] = 0;
                    return;
                }
            }
            
            // Mark thread as READY (state = 1)
            ::Memory::Write16(runningContext + 0x2C8u, 1);
            
            // Add running thread back to its priority queue
            const int32_t prio = static_cast<int32_t>(::Memory::Read32(runningContext + 0x2D0u));
            LinkThreadOnRunQueue(runningContext, prio);
            MarkRunQueuePending(prio);
        }

        // If the context is not preemptible, save it and return when it resumes.
        // This matches OSSaveContext semantics used by the original scheduler.
        try {
            const uint16_t modeFlags = ::Memory::Read16(runningContext + 0x1A2u);
            if ((modeFlags & 0x0002u) == 0) {
                cpu->gpr[3] = runningContext;
                func_805BB410(cpu);
                if (cpu->gpr[3] != 0) {
                    cpu->gpr[3] = 0;
                    return;
                }
            }
        } catch (const ::Memory::AccessViolation& e) {
            RT_LOG(RT_TAG_OS) << "SelectThread: failed to read mode flags @0x"
                      << std::hex << e.address() << std::dec << std::endl;
        }
    }

    // Check if there are any runnable threads
    uint32_t reschedPending = ::Memory::Read32(kSchedulerPendingFlagAddr);
    if (reschedPending == 0) {
        // No threads to run - enter idle loop
        TryInvokeSwitchCallback(runningContext, 0, cpu);
        ::Memory::Write32(kOSRunningContextAddr, 0);
        
        // Set current context to idle thread context
        OS__SetCurrentContext_801a1e70(kIdleThreadContextAddr);
        
        const bool timeIdle = VI_HLE_IdleTimingEnabled();
        // Always timed: the CPU boost hint reports each frame's work without these waits.
        const auto idleStart = std::chrono::steady_clock::now();
        int idleEnder = 5;
        while (true) {
            // Enable interrupts and idle until something becomes runnable.
            OS__EnableInterrupts_801a65c0();

            while (::Memory::Read32(kSchedulerPendingFlagAddr) == 0) {
                if (DetClock::Enabled()) {
                    DeterministicIdleStep(cpu);
                    continue;
                }
                auto lapStart = timeIdle ? std::chrono::steady_clock::now() : std::chrono::steady_clock::time_point{};
                const auto lap = [&](int step) {
                    if (!timeIdle) return;
                    const auto t = std::chrono::steady_clock::now();
                    g_idleStepNanos[step] += static_cast<uint64_t>(
                        std::chrono::duration_cast<std::chrono::nanoseconds>(t - lapStart).count());
                    lapStart = t;
                };
                ProcessSleepTimers(cpu);
                const auto noteEnder = [&](int ender) {
                    if (timeIdle && idleEnder == 5 && ::Memory::Read32(kSchedulerPendingFlagAddr) != 0) {
                        idleEnder = ender;
                    }
                };
                lap(0);
                noteEnder(0);
                // Dolphin models DSP audio DMA as an independent 4 kHz timing
                // event.  Poll it from the guest scheduler instead of batching
                // completed 3 ms DMA blocks at VI retrace cadence.  A completed
                // block wakes SoundThread and sets the scheduler pending mask.
                Audio_HLE_Poll(cpu);
                lap(1);
                noteEnder(1);
                if (::Memory::Read32(kSchedulerPendingFlagAddr) != 0) {
                    break;
                }
                VI_HLE_PollRetraceIdle(cpu);
                lap(2);
                noteEnder(2);
                if (Fiber::GuestFiberManager::IsInitialized()) {
                    Fiber::GuestFiberManager::ProcessTimerEvents(cpu);
                }
                lap(3);
                noteEnder(3);
                ProcessAlarmQueue(cpu, 8);
                lap(4);
                noteEnder(4);
                if (::Memory::Read32(kSchedulerPendingFlagAddr) != 0) {
                    break;
                }
                VI_HLE_WaitForNextRetracePoll();
                lap(5);
                if (timeIdle) ++g_idleStepNanos[6];
            }

            OS__DisableInterrupts_801a65ac();
            reschedPending = ::Memory::Read32(kSchedulerPendingFlagAddr);
            if (reschedPending != 0) {
                break;
            }
        }

        const uint64_t idleNanos = static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - idleStart).count());
        VI_HLE_AddSchedulerIdle(idleNanos);
        if (timeIdle) {
            VI_HLE_NoteSchedulerIdle(idleNanos, idleEnder, runningContext);
        }
        OS__ClearContext_801a2098(kIdleThreadContextAddr);
    }

    // Clear reschedule counter
    ::Memory::Write32(kSchedulerReschedCounterAddr, 0);

    // Note: When the current thread is already in WAITING state (not RUNNING),
    // we skip the preemptibility check entirely, matching the original OS behavior.
    // The preemptibility check only applies when the thread is RUNNING and we're
    // deciding whether to preempt it.

    // Find highest priority thread
    uint32_t pendingMask = ::Memory::Read32(kSchedulerPendingFlagAddr);
    
    if (pendingMask == 0) {
        // No runnable threads in the run queue at this point
        cpu->gpr[3] = 0;
        return;
    }
    
    uint32_t priorityLevel = 0;
    uint32_t queueEntry = 0;
    uint32_t nextThread = 0;
    while (true) {
        priorityLevel = PPC_Cntlzw(pendingMask);
        queueEntry = kThreadQueueArrayAddr + (priorityLevel * 8);
        nextThread = ::Memory::Read32(queueEntry);

        if (nextThread == 0) {
            RT_LOG(RT_TAG_OS) << "SelectThread: ERROR - pending bit set but no thread in queue!" << std::endl;
            const uint32_t mask = ~(1u << (31 - priorityLevel));
            ::Memory::Write32(kSchedulerPendingFlagAddr, pendingMask & mask);
            pendingMask = ::Memory::Read32(kSchedulerPendingFlagAddr);
            if (pendingMask == 0) {
                cpu->gpr[3] = 0;
                return;
            }
            continue;
        }

        const uint16_t state = ::Memory::Read16(nextThread + kThreadStateOffset);
        if (ThreadStateIsTerminated(state) || Fiber::GuestFiberManager::IsTerminated(nextThread)) {
            RemoveThreadFromQueue(nextThread);
            pendingMask = ::Memory::Read32(kSchedulerPendingFlagAddr);
            if (pendingMask == 0) {
                cpu->gpr[3] = 0;
                return;
            }
            continue;
        }

        break;
    }

    // Remove thread from queue head
    const uint32_t threadNext = PopThreadQueueHead(queueEntry, nextThread);

    // If queue is now empty, clear the pending bit
    if (threadNext == 0) {
        const uint32_t mask = ~(1u << (31 - priorityLevel));
        ::Memory::Write32(kSchedulerPendingFlagAddr, pendingMask & mask);
    }

    // Clear thread's queue pointer
    ::Memory::Write32(nextThread + 0x2DCu, 0);
    
    // Set thread to RUNNING state
    ::Memory::Write16(nextThread + 0x2C8u, 2);

    if (nextThread != runningContext) {
        g_schedulerSwitches.fetch_add(1, std::memory_order_relaxed);
    }
    // Invoke switch callback
    TryInvokeSwitchCallback(runningContext, nextThread, cpu);

    // Update running context
    ::Memory::Write32(kOSRunningContextAddr, nextThread);
    
    // Set as current context
    OS__SetCurrentContext_801a1e70(nextThread);

    // Use fiber-based context switch if available
    if (Fiber::GuestFiberManager::IsInitialized()) {
        uint32_t currentGuestThread = Fiber::GuestFiberManager::GetCurrentGuestThread();
        
        // If we don't have a current guest fiber but we DO have a running context,
        // register the running context as the "main thread" fiber.
        // This allows the main thread to participate in fiber switching.
        if (currentGuestThread == 0 && runningContext != 0) {
            if (!Fiber::GuestFiberManager::HasFiber(runningContext)) {
                Fiber::GuestFiberManager::RegisterMainThreadAsFiber(runningContext, cpu);
            }
            // Whether we registered it or it already existed, use it as the current thread
            currentGuestThread = runningContext;
        }
        
        // Check if target thread has a fiber
        if (!Fiber::GuestFiberManager::HasFiber(nextThread)) {
            // No fiber for target thread - this can happen if the thread was created
            // by translated code that didn't go through our HLE. Just continue.
            cpu->gpr[3] = nextThread;
            OS__LoadContext_801a1f58(cpu);
            return;
        }
        
        // If we still don't have a current guest thread (no running context),
        // we can't do a proper fiber switch. Just return and let the caller handle it.
        if (currentGuestThread == 0) {
            Fiber::GuestFiberManager::SwitchToThread(nextThread, cpu);
            return;
        }
        
        // Perform the fiber switch!
        Fiber::GuestFiberManager::SwitchToThread(nextThread, cpu);
        // When we return here, we've been switched back
        return;
    }
    
    // Fallback to blocking InvokeIndirectJump (original behavior)
    cpu->gpr[3] = nextThread;
    OS__LoadContext_801a1f58(cpu);
}

PPC_NATIVE_OVERRIDE_VOID(805C28F0, SelectThread_801a9c08, (CpuContext* ctx), (ctx));

// ============================================================================
// OSWakeupThread HLE - drain a thread queue and mark threads runnable
// Address: 0x801B5D80
// ============================================================================
static void WakeupThreadQueue(CpuContext* ctx, bool allowImmediateReschedule)
{
    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    const uint32_t queueAddr = cpu->gpr[3];
    if (queueAddr == 0) {
        return;
    }

    const int32_t irqState = OS__DisableInterrupts_801a65ac();
    bool resched = false;
    constexpr int kMaxWake = 256;
    int woke = 0;

    while (woke < kMaxWake) {
        const uint32_t thread = ::Memory::Read32(queueAddr);
        if (thread == 0) {
            break;
        }

        PopThreadQueueHead(queueAddr, thread);

        const uint16_t state = ::Memory::Read16(thread + kThreadStateOffset);
        if (ThreadStateIsTerminated(state) || Fiber::GuestFiberManager::IsTerminated(thread)) {
            ::Memory::Write32(thread + kThreadQueueOffset, 0);
            ::Memory::Write32(thread + kThreadNextOffset, 0);
            ::Memory::Write32(thread + kThreadPrevOffset, 0);
            woke++;
            continue;
        }

        // Mark READY
        ::Memory::Write16(thread + 0x2C8u, 1);

        const int32_t suspend = static_cast<int32_t>(::Memory::Read32(thread + 0x2CCu));
        if (suspend < 1) {
            int32_t prio = static_cast<int32_t>(::Memory::Read32(thread + 0x2D0u));
            if (prio < 0) prio = 0;
            if (prio > 31) prio = 31;
            LinkThreadOnRunQueue(thread, prio);

            if (Fiber::GuestFiberManager::IsInitialized()) {
                if (thread == kDefaultThreadContextAddr && !Fiber::GuestFiberManager::HasFiber(thread)) {
                    Fiber::GuestFiberManager::RegisterMainThreadAsFiber(thread, cpu);
                }
                Fiber::GuestFiberManager::ResumeGuestThread(thread);
            }

            MarkRunQueuePending(prio);
            resched = true;
        }

        woke++;
    }

    if (woke >= kMaxWake) {
        RT_LOG(RT_TAG_OS) << "OSWakeupThread: hit safety limit, possible queue cycle at 0x"
                  << std::hex << queueAddr << std::dec << std::endl;
    }

    if (allowImmediateReschedule && resched && !VI_HLE_IsAdvancingRetrace()) {
        cpu->gpr[3] = 0;
        SelectThread_801a9c08(cpu);
    }

    OS__RestoreInterrupts_801a65d4(irqState);
}

extern "C" void OSWakeupThread_HLE_801aaaa4(CpuContext* ctx)
{
    WakeupThreadQueue(ctx, true);
}

void OS_HLE_WakeupThreadNoReschedule(CpuContext* ctx, uint32_t waitQueue)
{
    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    const uint32_t savedR3 = cpu->gpr[3];
    cpu->gpr[3] = waitQueue;
    WakeupThreadQueue(cpu, false);
    cpu->gpr[3] = savedR3;
}

PPC_NATIVE_OVERRIDE_VOID(805C3730, OSWakeupThread_HLE_801aaaa4, (CpuContext* ctx), (ctx));

extern "C" void OSSleepThread_HLE_801aa9b8(CpuContext* ctx);

extern "C" void OSLockMutex_HLE_801a7ee4(CpuContext* ctx)
{
    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    const uint32_t mutexPtr = cpu->gpr[3];
    if (mutexPtr == 0) {
        return;
    }

    const int32_t irqState = OS__DisableInterrupts_801a65ac();

    try {
        const uint32_t currentThread = ::Memory::Read32(kOSRunningContextAddr);
        if (currentThread == 0) {
            OS__RestoreInterrupts_801a65d4(irqState);
            return;
        }

        while (true) {
            const uint32_t ownerThread = ::Memory::Read32(mutexPtr + kMutexOwnerOffset);
            if (ownerThread == 0) {
                ::Memory::Write32(mutexPtr + kMutexOwnerOffset, currentThread);
                const uint32_t count = ::Memory::Read32(mutexPtr + kMutexCountOffset);
                ::Memory::Write32(mutexPtr + kMutexCountOffset, count + 1u);
                LinkMutexToThread(currentThread, mutexPtr);
                break;
            }

            if (ownerThread == currentThread) {
                const uint32_t count = ::Memory::Read32(mutexPtr + kMutexCountOffset);
                ::Memory::Write32(mutexPtr + kMutexCountOffset, count + 1u);
                break;
            }

            ::Memory::Write32(currentThread + kThreadMutexOffset, mutexPtr);
            const int32_t priority =
                static_cast<int32_t>(::Memory::Read32(currentThread + kThreadPriorityOffset));
            PromoteThreadPriority(ownerThread, priority);

            cpu->gpr[3] = mutexPtr;
            OSSleepThread_HLE_801aa9b8(cpu);
            ::Memory::Write32(currentThread + kThreadMutexOffset, 0);
        }
    } catch (const ::Memory::AccessViolation& e) {
        LogMemoryError(RT_TAG_OS, "OSLockMutex", e);
    }

    OS__RestoreInterrupts_801a65d4(irqState);
}
PPC_NATIVE_OVERRIDE_VOID(805C0AA0, OSLockMutex_HLE_801a7ee4, (CpuContext* ctx), (ctx));

extern "C" void OSUnlockMutex_HLE_801a7fc0(CpuContext* ctx)
{
    CpuContext* cpu = ctx ? ctx : &GetPersistentCpuContext();
    const uint32_t mutexPtr = cpu->gpr[3];
    if (mutexPtr == 0) {
        return;
    }

    const int32_t irqState = OS__DisableInterrupts_801a65ac();

    try {
        const uint32_t currentThread = ::Memory::Read32(kOSRunningContextAddr);
        if (currentThread == 0) {
            OS__RestoreInterrupts_801a65d4(irqState);
            return;
        }

        if (::Memory::Read32(mutexPtr + kMutexOwnerOffset) == currentThread) {
            const uint32_t count = ::Memory::Read32(mutexPtr + kMutexCountOffset) - 1u;
            ::Memory::Write32(mutexPtr + kMutexCountOffset, count);
            if (count == 0) {
                UnlinkMutexFromThread(currentThread, mutexPtr);
                ::Memory::Write32(mutexPtr + kMutexOwnerOffset, 0);

                const int32_t effectivePriority =
                    static_cast<int32_t>(::Memory::Read32(currentThread + kThreadPriorityOffset));
                const int32_t basePriority =
                    static_cast<int32_t>(::Memory::Read32(currentThread + kThreadBasePriorityOffset));
                if (effectivePriority < basePriority) {
                    const int32_t recomputedPriority = ComputeThreadEffectivePriority(currentThread);
                    ::Memory::Write32(currentThread + kThreadPriorityOffset,
                                      static_cast<uint32_t>(recomputedPriority));
                }

                cpu->gpr[3] = mutexPtr;
                OSWakeupThread_HLE_801aaaa4(cpu);
            }
        }
    } catch (const ::Memory::AccessViolation& e) {
        LogMemoryError(RT_TAG_OS, "OSUnlockMutex", e);
    }

    OS__RestoreInterrupts_801a65d4(irqState);
    if (irqState != 0) {
        PreemptAtSafePointGated(kPreemptUnlockMutex);  // interrupts back on: a safe point (below)
    }
}
PPC_NATIVE_OVERRIDE_VOID(805C0B80, OSUnlockMutex_HLE_801a7fc0, (CpuContext* ctx), (ctx));

// ============================================================================
// Preemption at safe points (BASARA_PREEMPT=0 turns it off; never in deterministic mode)
// ============================================================================
// On the console a thread runs until a higher-priority one becomes ready: OSSleepTicks' alarm, a
// retrace or any other interrupt that readies one switches to it on the way out of the interrupt
// (__OSReschedule), whatever the running thread was doing. Here guest threads are fibers that switch
// only where the running one blocks (OSSleepThread, OSSleepTicks, a wakeup, the idle loop), and sleep
// timers are delivered only in SelectThread and the idle loop: the interrupt pumps (OSRestoreInterrupts,
// GXBegin, the retrace pacing in GXCopyDisp, Aurora's frame waits) deliver alarms, retraces and audio
// with the scheduler held. So a thread that works or spins without blocking kept every higher-priority
// one off the CPU. Utage's game thread paces its frames itself: sMain's timing pass (0x80716A60)
// busy-waits on OSGetTime, GXCopyDisp waits for the GPU and the retrace on the host. On slow phones
// sSound::StreamThread (priority 2, a 1 ms OSSleepTicks loop, the only thread that refills a voice's
// ring and stops it at its end) went unserved for 1 to 12 seconds, and the voice looped its ring
// (issue #5). Now the guest calls where interrupts come back on (the OSRestoreInterrupts pump, the
// end of OSUnlockMutex) and OSGetTime do what the interrupt return would, at most every 0.5 ms:
// deliver the sleep timers that came due and switch to a higher-priority ready thread. The running
// thread goes back on its run queue and comes back later with its registers as they were.
// Not here: interrupts off, the scheduler held (OSDisableScheduler, a deferred callback batch, an
// alarm handler), inside a retrace or an interrupt callback (those run on a private copy of the
// registers), or a running thread the OS does not show as running. Suspended threads stay off the
// run queues, so they never run. Natives calling these keep their translator contracts: the full
// register file is put back before the guest call returns.
namespace {
constexpr int64_t kPreemptIntervalNanos = 500'000;
constexpr uint64_t kPreemptTimeBaseTicks = TimeBaseContract::kTicksPerSecond / 2000u;  // 0.5 ms
constexpr int64_t kPreemptLogNanos = 60'000'000'000;

bool PreemptOn()
{
    static const bool s_on = [] {
        const char* v = std::getenv("BASARA_PREEMPT");
        const bool on = v == nullptr || v[0] != '0';
        RT_LOGF(RT_TAG_OS, "preempt: %s (a higher-priority guest thread runs at the next safe point; "
                "BASARA_PREEMPT=0 turns it off)\n", on ? "on" : "off");
        return on;
    }();
    return s_on;
}

int64_t PreemptNanos(std::chrono::steady_clock::time_point t)
{
    return std::chrono::duration_cast<std::chrono::nanoseconds>(t.time_since_epoch()).count();
}

void PreemptNoteMax(std::atomic<int64_t>& slot, int64_t value)
{
    int64_t seen = slot.load(std::memory_order_relaxed);
    while (value > seen && !slot.compare_exchange_weak(seen, value, std::memory_order_relaxed)) {
    }
}

std::atomic<uint64_t> g_preemptLastTimeBase{0};
std::atomic<int64_t> g_preemptNextNanos{0};
// The last look, and the scheduler's switch count then: a look with the same count finds the same
// thread running since, so a higher-priority one readied in between waited at most that long.
std::atomic<int64_t> g_preemptLastCheckNanos{0};
std::atomic<uint64_t> g_preemptLastCheckSwitches{0};
thread_local uint32_t g_preemptCalls = 0;
thread_local bool g_inPreempt = false;
// The minute's log (PreemptStatsTick).
std::atomic<uint32_t> g_preemptSwitches[kPreemptSiteCount] = {};
std::atomic<int64_t> g_preemptLongestWaitNanos{0};
std::atomic<int64_t> g_sleepLatestNanos{0};
std::atomic<uint32_t> g_sleepLatestThread{0};
std::atomic<int64_t> g_preemptLogDueNanos{0};

// One look: true when a higher-priority thread ran before this one came back.
bool PreemptNow(PreemptSite site, std::chrono::steady_clock::time_point now)
{
    // Deterministic mode keeps only the time-base site: PreemptAtTimeBase looks every so many ticks of
    // the guest's own (virtual) time base, the same on every device, and the sleep timers it delivers
    // are virtual too. The other sites look by the host clock. So sMain's spin on OSGetTime still lets
    // sSound's StreamThread in on time (issue #5) in network play.
    if (g_inPreempt || (DetClock::Enabled() && site != kPreemptGetTime) || !Fiber::GuestFiberManager::IsInitialized() ||
        !g_interrupts_enabled.load(std::memory_order_relaxed) || VI_HLE_IsAdvancingRetrace()) {
        return false;
    }
    // The live register file: all guest threads share the persistent context, and an interrupt
    // callback's private copy means this is not the running thread's own code.
    CpuContext* cpu = TryGetCpuContext();
    if (cpu == nullptr || cpu != &GetPersistentCpuContext() || ::Memory::Read32(kSchedulerIdleFlagAddr) != 0) {
        return false;
    }
    const uint32_t running = ::Memory::Read32(kOSRunningContextAddr);
    if (running == 0 || ::Memory::Read32(kOSCurrentContextAddr) != running ||
        ::Memory::Read16(running + kThreadStateOffset) != kThreadStateRunning) {
        return false;
    }
    const uint32_t fiberThread = Fiber::GuestFiberManager::GetCurrentGuestThread();
    if (fiberThread != 0 && fiberThread != running) {
        return false;
    }
    const int32_t priority = static_cast<int32_t>(::Memory::Read32(running + kThreadPriorityOffset));
    if (priority <= 0 || priority > 31) {
        return false;
    }

    const int64_t nowNanos = PreemptNanos(now);
    const int64_t lastCheck = g_preemptLastCheckNanos.exchange(nowNanos, std::memory_order_relaxed);
    const uint64_t switchesNow = g_schedulerSwitches.load(std::memory_order_relaxed);
    const bool ranSinceCheck =
        lastCheck != 0 && g_preemptLastCheckSwitches.exchange(switchesNow, std::memory_order_relaxed) == switchesNow;
    const auto earliestSleep = EarliestSleepDeadline();
    const CpuContext saved = *cpu;

    // The sleep timers that came due, as their alarms would: the sleepers become ready here with the
    // scheduler held, so nothing switches inside; the switch is below.
    g_inPreempt = true;
    OS_HLE_BeginDeferredGuestCallbacks();
    try {
        ProcessSleepTimers(cpu);
    } catch (...) {
        OS_HLE_EndDeferredGuestCallbacks();
        g_inPreempt = false;
        *cpu = saved;
        throw;
    }
    OS_HLE_EndDeferredGuestCallbacks();
    g_inPreempt = false;

    ResyncRunQueueBits();  // the bits as SelectThread will see them
    const uint32_t ready = ::Memory::Read32(kSchedulerPendingFlagAddr);
    if (ready == 0 || static_cast<int32_t>(PPC_Cntlzw(ready)) >= priority) {
        *cpu = saved;
        return false;
    }

    // SelectThread(0) puts this thread back on its run queue and switches to the higher-priority one;
    // the switch keeps this thread's registers and brings them back when it runs again. The copy
    // above undoes what the scheduler wrote into them meanwhile (r3, the switch callback's).
    const int32_t level = OS__DisableInterrupts_801a65ac();
    cpu->gpr[3] = 0;
    const auto beforeSwitch = std::chrono::steady_clock::now();
    SelectThread_801a9c08(cpu);
    const uint64_t switchesAfter = g_schedulerSwitches.load(std::memory_order_relaxed);
    const bool switched = switchesAfter != switchesNow;
    if (switched) {
        g_preemptAwayNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now() - beforeSwitch).count()), std::memory_order_relaxed);
    }
    *cpu = saved;
    MkwApplyHostNiMode(cpu->fpscr);
    OS__RestoreInterrupts_801a65d4(level);

    if (switched) {
        g_preemptSwitches[site].fetch_add(1, std::memory_order_relaxed);
        // How long the thread it ran had been ready: from its sleep deadline, or (readied some other
        // way) at most since the previous look, if this thread ran all along since.
        int64_t wait = ranSinceCheck ? nowNanos - lastCheck : 0;
        if (earliestSleep <= now) {
            wait = nowNanos - PreemptNanos(earliestSleep);
        }
        PreemptNoteMax(g_preemptLongestWaitNanos, wait);
        // This thread runs again from here.
        g_preemptLastCheckSwitches.store(switchesAfter, std::memory_order_relaxed);
        g_preemptLastCheckNanos.store(PreemptNanos(std::chrono::steady_clock::now()), std::memory_order_relaxed);
    }
    return switched;
}
} // namespace

uint64_t OS_HLE_PreemptAwayNanos()
{
    return g_preemptAwayNanos.load(std::memory_order_relaxed);
}

bool OsHleInternal::PreemptAtTimeBase(uint64_t timeBase)
{
    // Unsigned: a time base that went back (a pause) starts a new interval at once.
    if (timeBase - g_preemptLastTimeBase.load(std::memory_order_relaxed) < kPreemptTimeBaseTicks) {
        return false;
    }
    g_preemptLastTimeBase.store(timeBase, std::memory_order_relaxed);
    return PreemptOn() && PreemptNow(kPreemptGetTime, std::chrono::steady_clock::now());
}

void OsHleInternal::PreemptAtSafePoint(PreemptSite site)
{
    if (!PreemptOn()) {
        return;
    }
    const auto now = std::chrono::steady_clock::now();
    g_preemptNextNanos.store(PreemptNanos(now) + kPreemptIntervalNanos, std::memory_order_relaxed);
    PreemptNow(site, now);
}

void OsHleInternal::PreemptAtSafePointGated(PreemptSite site)
{
    // A clock read on every call would cost more than some of the calls: one in 8 looks.
    if ((++g_preemptCalls & 7u) != 0 || !PreemptOn()) {
        return;
    }
    const auto now = std::chrono::steady_clock::now();
    const int64_t nowNanos = PreemptNanos(now);
    if (nowNanos < g_preemptNextNanos.load(std::memory_order_relaxed)) {
        return;
    }
    g_preemptNextNanos.store(nowNanos + kPreemptIntervalNanos, std::memory_order_relaxed);
    PreemptNow(site, now);
}

void OsHleInternal::NoteSleepTimerWake(uint32_t threadPtr, int64_t lateNanos)
{
    if (lateNanos > g_sleepLatestNanos.load(std::memory_order_relaxed)) {
        g_sleepLatestNanos.store(lateNanos, std::memory_order_relaxed);
        g_sleepLatestThread.store(threadPtr, std::memory_order_relaxed);
    }
}

// Once a minute: the switches made at safe points, the longest a ready higher-priority thread waited
// for one, and the latest a sleep timer was delivered (with preemption off too, for comparison).
void OsHleInternal::PreemptStatsTick(std::chrono::steady_clock::time_point now)
{
    const int64_t nowNanos = PreemptNanos(now);
    int64_t due = g_preemptLogDueNanos.load(std::memory_order_relaxed);
    if (due == 0) {
        g_preemptLogDueNanos.compare_exchange_strong(due, nowNanos + kPreemptLogNanos, std::memory_order_relaxed);
        return;
    }
    if (nowNanos < due ||
        !g_preemptLogDueNanos.compare_exchange_strong(due, nowNanos + kPreemptLogNanos, std::memory_order_relaxed)) {
        return;
    }
    uint32_t switches[kPreemptSiteCount] = {};
    uint32_t total = 0;
    for (int i = 0; i < kPreemptSiteCount; ++i) {
        switches[i] = g_preemptSwitches[i].exchange(0, std::memory_order_relaxed);
        total += switches[i];
    }
    const int64_t wait = g_preemptLongestWaitNanos.exchange(0, std::memory_order_relaxed);
    const int64_t late = g_sleepLatestNanos.exchange(0, std::memory_order_relaxed);
    const uint32_t lateThread = g_sleepLatestThread.exchange(0, std::memory_order_relaxed);
    RT_LOGF(RT_TAG_OS,
            "preempt (60 s): %u switches to a higher-priority thread at safe points (OSGetTime %u, "
            "OSRestoreInterrupts %u, OSUnlockMutex %u), longest wait of a ready higher-priority thread %.1f ms; "
            "sleep timers delivered up to %.1f ms late (thread 0x%08X)%s\n",
            total, switches[kPreemptGetTime], switches[kPreemptRestoreInterrupts], switches[kPreemptUnlockMutex],
            static_cast<double>(wait) / 1e6, static_cast<double>(late) / 1e6, lateThread,
            PreemptOn() ? "" : "; preemption off (BASARA_PREEMPT=0)");
}

