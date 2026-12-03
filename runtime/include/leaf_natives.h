#pragma once
// Included by abi_bridge.h after KnownGuardFreeNativeCpuCall: the typed natives a translated call
// reaches with a plain call (InvokeDirectCpu), without the registry lookup, the r14-r31 copy and the
// thread-local scopes a native call otherwise pays (TryDispatchResolvedCpuTarget). Chosen from the
// PGO profile of 2026-11-28 (calls a game frame, all scenes; a battle frame makes about three times
// as many): the hottest natives whose code reads only its arguments, writes only r3, and never runs
// guest code, switches guest threads or needs the context scope. Left out: OSGetTime, OSLockMutex,
// OSUnlockMutex and OSRestoreInterrupts (preemption safe points), GXBegin and the FIFO writes (they
// pump retraces, alarms and audio), GXCallDisplayList, the draw-sync and copy calls, the DSP mail and
// AI DMA calls. Arguments as AbiTrampoline::LoadArgument takes them: integers from r3 up (the ninth
// from the caller's stack), floats from f1 up. BASARA_LEAF_NATIVES=0 sends them back through the registry.

extern "C" {
void DCStoreRangeNoSync_801a16b8(uint32_t, uint32_t);
void GX__ClearVtxDesc_8016dc34();
void GX__LoadTexObj_80170f2c(uint32_t, uint32_t);
void GX__SetZScaleOffset_80173400(float, float);
void GX__SetArray_8016e32c(uint32_t, uint32_t, uint32_t);
void PPCSync_8012e59c();
void GX__SetProjection_8017301c(uint32_t, uint32_t);
void GX__InitTexObjLOD_80170a4c(uint32_t, uint32_t, uint32_t, float, float, float, uint32_t, uint32_t, uint32_t);
void GX__LoadPosMtxImm_8017310c(uint32_t, uint32_t);
void GX__SetScissor_80173430(uint32_t, uint32_t, uint32_t, uint32_t);
void DCFlushRangeNoSync_801a168c(uint32_t, uint32_t);
void GX__SetViewport_801733b4(float, float, float, float, float, float);
void GX__SetAlphaCompare_80172088(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__InitTlutObj_80170f80(uint32_t, uint32_t, uint32_t, uint32_t);
void GX__LoadTlut_80170fa8(uint32_t, uint32_t);
void GX__InitTexObjCI_80170a04(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void DCFlushRange_801a162c(uint32_t, uint32_t);
void GX__LoadTexMtxImm_80173234(uint32_t, uint32_t, uint32_t);
void DCInvalidateRange_801a1600(uint32_t, uint32_t);
void GX__SetZCompLoc_80172858(uint32_t);
void GX__SetTevSwapModeTable_8017200c(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__InitTexObj_801707f8(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetTevKColorSel_80171f30(uint32_t, uint32_t);
void GX__SetTevKAlphaSel_80171f80(uint32_t, uint32_t);
void GX__SetTevColorIn_80171ce0(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetTevAlphaIn_80171d20(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetTevOrder_8017214c(uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetTevSwapMode_80171fd0(uint32_t, uint32_t, uint32_t);
void GX__SetTevColorOp_80171d60(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetTevAlphaOp_80171db8(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetTevDirect_80171b58(uint32_t);
void GX__SetNumTevStages_801722a8(uint32_t);
void GX__SetNumIndStages_80171b38(uint32_t);
void GX__SetColorUpdate_801727cc(uint32_t);
void GX__SetAlphaUpdate_801727f8(uint32_t);
void GX__SetBlendMode_8017277c(uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetChanAmbColor_Basara(uint32_t, uint32_t);
void GX__SetChanMatColor_Basara(uint32_t, uint32_t);
void GX__SetChanCtrl_80170570(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
int32_t Strcmp_HLE_802e1ab4(uint32_t, uint32_t);
void GX__SetZMode_80172824(uint32_t, uint32_t, uint32_t);
void GX__InvalidateTexAll_80171110();
void GX__SetTexCoordGen2_8016e37c(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void GX__SetCurrentMtx_80173214(uint32_t);
void GX__SetNumTexGens_8016e5a4(uint32_t);
void GX__SetNumChans_8017054c(uint32_t);
void GX__SetVtxDescv_8016d608(uint32_t);
void GX__SetVtxAttrFmtv_8016de08(uint32_t, uint32_t);
void GX__LoadLightObjImm_80170320(uint32_t, uint32_t);
void GX__SetCullMode_8016f3b8(uint32_t);
}

#define MKW_GUARD_FREE_NATIVE(addr, invoke)                       \
    template <>                                                   \
    struct KnownGuardFreeNativeCpuCall<0x##addr##u> {             \
        static constexpr bool kAvailable = true;                  \
        static inline void Invoke(CpuContext* c) { invoke }       \
    };

MKW_GUARD_FREE_NATIVE(805BABB0, DCStoreRangeNoSync_801a16b8(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 195 a frame
MKW_GUARD_FREE_NATIVE(8059FAC0, GX__ClearVtxDesc_8016dc34();)  // 170 a frame
MKW_GUARD_FREE_NATIVE(805A2D40, GX__LoadTexObj_80170f2c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 157 a frame
MKW_GUARD_FREE_NATIVE(805A4D50, GX__SetZScaleOffset_80173400(static_cast<float>(c->fpr[1].d), static_cast<float>(c->fpr[2].d));)  // 137 a frame
MKW_GUARD_FREE_NATIVE(8059FEF0, GX__SetArray_8016e32c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]));)  // 93 a frame
MKW_GUARD_FREE_NATIVE(80561740, PPCSync_8012e59c();)  // 82 a frame
MKW_GUARD_FREE_NATIVE(805A4990, GX__SetProjection_8017301c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 77 a frame
MKW_GUARD_FREE_NATIVE(805A27D0, GX__InitTexObjLOD_80170a4c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<float>(c->fpr[1].d), static_cast<float>(c->fpr[2].d), static_cast<float>(c->fpr[3].d), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]), static_cast<uint32_t>(c->gpr[8]));)  // 76 a frame
MKW_GUARD_FREE_NATIVE(805A4A50, GX__LoadPosMtxImm_8017310c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 75 a frame
MKW_GUARD_FREE_NATIVE(805A4D80, GX__SetScissor_80173430(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]));)  // 61 a frame
MKW_GUARD_FREE_NATIVE(805BAB80, DCFlushRangeNoSync_801a168c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 59 a frame
MKW_GUARD_FREE_NATIVE(805A4D20, GX__SetViewport_801733b4(static_cast<float>(c->fpr[1].d), static_cast<float>(c->fpr[2].d), static_cast<float>(c->fpr[3].d), static_cast<float>(c->fpr[4].d), static_cast<float>(c->fpr[5].d), static_cast<float>(c->fpr[6].d));)  // 57 a frame
MKW_GUARD_FREE_NATIVE(805A3EE0, GX__SetAlphaCompare_80172088(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]));)  // 57 a frame
MKW_GUARD_FREE_NATIVE(805A2DA0, GX__InitTlutObj_80170f80(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]));)  // 51 a frame
MKW_GUARD_FREE_NATIVE(805A2DD0, GX__LoadTlut_80170fa8(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 51 a frame
MKW_GUARD_FREE_NATIVE(805A2780, GX__InitTexObjCI_80170a04(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]), static_cast<uint32_t>(c->gpr[8]), static_cast<uint32_t>(c->gpr[9]), static_cast<uint32_t>(c->gpr[10]), static_cast<uint32_t>(Memory::Read32(c->gpr[1] + 8u)));)  // 51 a frame
MKW_GUARD_FREE_NATIVE(805BAB20, DCFlushRange_801a162c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 44 a frame
MKW_GUARD_FREE_NATIVE(805A4B90, GX__LoadTexMtxImm_80173234(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]));)  // 33 a frame
MKW_GUARD_FREE_NATIVE(805BAAF0, DCInvalidateRange_801a1600(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 32 a frame
MKW_GUARD_FREE_NATIVE(805A46D0, GX__SetZCompLoc_80172858(static_cast<uint32_t>(c->gpr[3]));)  // 27 a frame
MKW_GUARD_FREE_NATIVE(805A3E60, GX__SetTevSwapModeTable_8017200c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]));)  // 27 a frame
MKW_GUARD_FREE_NATIVE(805A2570, GX__InitTexObj_801707f8(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]), static_cast<uint32_t>(c->gpr[8]), static_cast<uint32_t>(c->gpr[9]), static_cast<uint32_t>(c->gpr[10]));)  // 24 a frame
MKW_GUARD_FREE_NATIVE(805A3D80, GX__SetTevKColorSel_80171f30(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A3DD0, GX__SetTevKAlphaSel_80171f80(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A3B10, GX__SetTevColorIn_80171ce0(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A3B50, GX__SetTevAlphaIn_80171d20(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A3FB0, GX__SetTevOrder_8017214c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A3E20, GX__SetTevSwapMode_80171fd0(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A3B90, GX__SetTevColorOp_80171d60(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]), static_cast<uint32_t>(c->gpr[8]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A3BF0, GX__SetTevAlphaOp_80171db8(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]), static_cast<uint32_t>(c->gpr[8]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A39B0, GX__SetTevDirect_80171b58(static_cast<uint32_t>(c->gpr[3]));)  // 16 a frame
MKW_GUARD_FREE_NATIVE(805A4110, GX__SetNumTevStages_801722a8(static_cast<uint32_t>(c->gpr[3]));)  // 15 a frame
MKW_GUARD_FREE_NATIVE(805A3990, GX__SetNumIndStages_80171b38(static_cast<uint32_t>(c->gpr[3]));)  // 15 a frame
MKW_GUARD_FREE_NATIVE(805A4630, GX__SetColorUpdate_801727cc(static_cast<uint32_t>(c->gpr[3]));)  // 15 a frame
MKW_GUARD_FREE_NATIVE(805A4660, GX__SetAlphaUpdate_801727f8(static_cast<uint32_t>(c->gpr[3]));)  // 15 a frame
MKW_GUARD_FREE_NATIVE(805A45E0, GX__SetBlendMode_8017277c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]));)  // 14 a frame
MKW_GUARD_FREE_NATIVE(805A20E0, GX__SetChanAmbColor_Basara(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 13 a frame
MKW_GUARD_FREE_NATIVE(805A21C0, GX__SetChanMatColor_Basara(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 13 a frame
MKW_GUARD_FREE_NATIVE(805A22D0, GX__SetChanCtrl_80170570(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]), static_cast<uint32_t>(c->gpr[8]), static_cast<uint32_t>(c->gpr[9]));)  // 13 a frame
MKW_GUARD_FREE_NATIVE(80824E0C, c->gpr[3] = static_cast<uint32_t>(Strcmp_HLE_802e1ab4(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4])));)  // 12 a frame
MKW_GUARD_FREE_NATIVE(805A4690, GX__SetZMode_80172824(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]));)  // 9 a frame
MKW_GUARD_FREE_NATIVE(805A2F40, GX__InvalidateTexAll_80171110();)  // 7 a frame
MKW_GUARD_FREE_NATIVE(8059FF40, GX__SetTexCoordGen2_8016e37c(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]), static_cast<uint32_t>(c->gpr[5]), static_cast<uint32_t>(c->gpr[6]), static_cast<uint32_t>(c->gpr[7]), static_cast<uint32_t>(c->gpr[8]));)  // 7 a frame
MKW_GUARD_FREE_NATIVE(805A4B70, GX__SetCurrentMtx_80173214(static_cast<uint32_t>(c->gpr[3]));)  // 7 a frame
MKW_GUARD_FREE_NATIVE(805A0190, GX__SetNumTexGens_8016e5a4(static_cast<uint32_t>(c->gpr[3]));)  // 7 a frame
MKW_GUARD_FREE_NATIVE(805A22A0, GX__SetNumChans_8017054c(static_cast<uint32_t>(c->gpr[3]));)  // 7 a frame
MKW_GUARD_FREE_NATIVE(8059F6D0, GX__SetVtxDescv_8016d608(static_cast<uint32_t>(c->gpr[3]));)  // 6 a frame
MKW_GUARD_FREE_NATIVE(8059FCA0, GX__SetVtxAttrFmtv_8016de08(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 6 a frame
MKW_GUARD_FREE_NATIVE(805A2060, GX__LoadLightObjImm_80170320(static_cast<uint32_t>(c->gpr[3]), static_cast<uint32_t>(c->gpr[4]));)  // 6 a frame
MKW_GUARD_FREE_NATIVE(805A0F90, GX__SetCullMode_8016f3b8(static_cast<uint32_t>(c->gpr[3]));)  // 6 a frame

#undef MKW_GUARD_FREE_NATIVE
