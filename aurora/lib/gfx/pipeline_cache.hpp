#pragma once

#include "common.hpp"

#include <functional>
#include <string_view>

namespace aurora::gfx::clear {
struct PipelineConfig;
} // namespace aurora::gfx::clear

namespace aurora::gx {
struct PipelineConfig;
} // namespace aurora::gx

namespace aurora::gfx {

using NewPipelineCallback = std::function<wgpu::RenderPipeline()>;

void initialize_pipeline_cache();
void shutdown_pipeline_cache();
void begin_pipeline_frame();
void end_pipeline_frame();
void set_skip_unready_pipelines(bool enabled) noexcept;
bool skip_unready_pipelines() noexcept;
uint32_t queued_pipeline_count() noexcept;

template <typename Config>
PipelineRef find_pipeline(ShaderType type, const Config& config, NewPipelineCallback&& cb);

bool wait_pipeline(PipelineRef ref, wgpu::RenderPipeline& pipeline);
bool try_pipeline(PipelineRef ref, wgpu::RenderPipeline& pipeline);
// Pipeline residency (fix/pvr-memory): idle GX pipelines let go of above a cap (level 0) or under memory
// pressure (1-3); a draw that needs one again builds it from its kept recipe. Returns how many went.
uint32_t trim_pipelines(int level, bool lowRam) noexcept;
struct PipelineResidency {
  uint32_t live = 0;          // built and held
  uint32_t evicted = 0;       // let go of, recipe kept
  uint32_t pending = 0;       // queued or building
  uint64_t evictedTotal = 0;  // this session
  uint64_t rebuiltTotal = 0;  // evicted ones a draw asked for again
};
PipelineResidency pipeline_residency() noexcept;
bool wait_pipeline_briefly(PipelineRef ref, wgpu::RenderPipeline& pipeline);
uint32_t dormant_pipeline_count() noexcept;
void discard_cached_pipelines();
uint32_t prewarm_cached_pipelines(bool keep);
// Waits indefinitely for a draw about to be committed to a persistent texture with no re-issue
// path. Separate from wait_pipeline so skip-unready mode never becomes blocking for other passes.
bool wait_pipeline_for_persistent_pass(PipelineRef ref, wgpu::RenderPipeline& pipeline);
// For the renderer's error callback, which runs on the thread that made the error: true if that thread is
// building a pipeline here. Then only this pipeline is lost, not the program.
bool note_pipeline_build_error(std::string_view message) noexcept;
// Whether the pipeline this thread is building has had such an error.
bool pipeline_build_failed() noexcept;
// Pipelines that have been building for so long: they count as done and leave the shader cache.
uint32_t give_up_stuck_pipelines(uint32_t seconds);

} // namespace aurora::gfx
