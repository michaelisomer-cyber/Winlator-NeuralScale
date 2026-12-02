// Winlator NeuralScale Multi-Backend Upscaler Dispatcher
//
// Streamlined 4-mode architecture:
//   1. FSR 3.1 (GPU)                 — AMD FidelityFX FSR 3.1 temporal upscaling (safe universal fallback)
//   2. Snapdragon GSR 2 (Adreno GPU) — Qualcomm 3-pass packed YCoCg temporal upscaling (fastest)
//   3. FSR 4.1.2 Lite (Hexagon NPU)  — Zero-copy AHB native S8 Hexagon HTP v81 NPU (Sync or Async)
//   4. FSR 4.1.2 Lite (Adreno GPU)   — Pure Vulkan DP4a compute with Tier 1 direct-out & SPD skip
#define _GNU_SOURCE
#include "fsr4_pipeline.h"
#include "fsr412_lite.h"
#include "fsr3_gpu.h"
#include "sgsr2_gpu.h"

#include <android/log.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define F4_TAG "WinlatorFSR4NPU"
#define F4_LOGI(...) __android_log_print(ANDROID_LOG_INFO, F4_TAG, __VA_ARGS__)
#define F4_LOGW(...) __android_log_print(ANDROID_LOG_WARN, F4_TAG, __VA_ARGS__)
#define F4_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, F4_TAG, __VA_ARGS__)

struct WlFsr4Pipeline {
    WlVkDispatch vk;

    WlFsr412Lite *fsr412_lite;
    int fsr412_lite_tried;
    WlFsr3Gpu *fsr3_gpu;
    int fsr3_gpu_tried;
    WlSgsr2Gpu *sgsr2_gpu;
    int sgsr2_gpu_tried;
    int last_engine;
};

static const char *resolve_fsr4_dir(void) {
    const char *dir = getenv("WINLATOR_FSR4_DIR");
    if (!dir || !*dir) dir = getenv("DM_FSR4_DIR");
    if (!dir || !*dir) dir = "/data/user/0/com.winlator.cmod/files/fsr4";
    return dir;
}

static const char *resolve_power_mode(void) {
    const char *pwr = getenv("WINLATOR_FSR4_POWER");
    return (pwr && *pwr) ? pwr : "balanced";
}

static const char *backend_display_name(int b) {
    switch (b) {
        case WL_FSR_BACKEND_FSR3_GPU:        return "FSR3.1-GPU";
        case WL_FSR_BACKEND_SGSR2_GPU:       return "SGSR2-Adreno";
        case WL_FSR_BACKEND_FSR4_1_LITE_NPU: return "FSR4.1-Lite-NPU";
        case WL_FSR_BACKEND_FSR4_1_LITE_GPU: return "FSR4.1-Lite-GPU";
        default:                             return "FSR4.1-Lite-GPU";
    }
}

static void record_blit_fallback(WlFsr4Pipeline *p, VkCommandBuffer cb,
                                 VkImage src, VkImageLayout src_lay, uint32_t rw, uint32_t rh,
                                 VkImage dst, VkImageLayout dst_lay, uint32_t ow, uint32_t oh) {
    VkImageMemoryBarrier pre[2] = {
        {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT, .dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT,
         .oldLayout = src_lay, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
         .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
         .image = src, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}},
        {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT, .dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT,
         .oldLayout = dst_lay, .newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
         .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
         .image = dst, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}},
    };
    p->vk.CmdPipelineBarrier(cb, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 0, NULL, 0, NULL, 2, pre);

    VkImageBlit region = {
        .srcSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
        .srcOffsets = {{0, 0, 0}, {(int32_t)rw, (int32_t)rh, 1}},
        .dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1},
        .dstOffsets = {{0, 0, 0}, {(int32_t)ow, (int32_t)oh, 1}},
    };
    p->vk.CmdBlitImage(cb, src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, dst, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region, VK_FILTER_LINEAR);

    VkImageMemoryBarrier post[2] = {
        {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_READ_BIT, .dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT,
         .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, .newLayout = src_lay,
         .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
         .image = src, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}},
        {VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER, .srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT, .dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT,
         .oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, .newLayout = dst_lay,
         .srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED, .dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED,
         .image = dst, .subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1}},
    };
    p->vk.CmdPipelineBarrier(cb, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, NULL, 0, NULL, 2, post);
}

WlFsr4Pipeline *wl_fsr4_pipe_create(const WlVkDispatch *vk) {
    WlFsr4Pipeline *p = (WlFsr4Pipeline *)calloc(1, sizeof *p);
    if (!p) return NULL;
    p->vk = *vk;
    p->last_engine = -1;
    return p;
}

void wl_fsr4_pipe_release_sync_events(WlFsr4Pipeline *p) {
    if (!p) return;
    if (p->fsr412_lite) wl_fsr412_lite_release_sync_events(p->fsr412_lite);
}

void wl_fsr4_pipe_destroy(WlFsr4Pipeline *p) {
    if (!p) return;
    wl_fsr4_pipe_release_sync_events(p);
    if (p->vk.DeviceWaitIdle) p->vk.DeviceWaitIdle(p->vk.device);
    if (p->fsr412_lite) { wl_fsr412_lite_destroy(p->fsr412_lite); p->fsr412_lite = NULL; }
    if (p->fsr3_gpu) { wl_fsr3_gpu_destroy(p->fsr3_gpu); p->fsr3_gpu = NULL; }
    if (p->sgsr2_gpu) { wl_sgsr2_gpu_destroy(p->sgsr2_gpu); p->sgsr2_gpu = NULL; }
    free(p);
}

uint64_t wl_fsr4_pipe_caps(const WlFsr4Pipeline *p) {
    uint64_t c = 1u; // bit 0: layer alive
    if (p && (wl_fsr412_lite_is_gpu_ready(p->fsr412_lite) ||
              wl_fsr3_gpu_is_ready(p->fsr3_gpu) ||
              wl_sgsr2_gpu_is_ready(p->sgsr2_gpu)))
        c |= (1u << 1) | (1u << 2);
    return c;
}

void wl_fsr4_pipe_diag(const WlFsr4Pipeline *p, const char **out_ahb, const char **out_npu_state) {
    const char *ahb = "pending";
    const char *npu = "standby";
    if (p) {
        switch (p->last_engine) {
            case WL_FSR_BACKEND_FSR3_GPU:
                ahb = "gpu_only";
                npu = wl_fsr3_gpu_is_ready(p->fsr3_gpu) ? "fsr3_gpu" : "standby";
                break;
            case WL_FSR_BACKEND_SGSR2_GPU:
                ahb = "gpu_only";
                npu = wl_sgsr2_gpu_is_ready(p->sgsr2_gpu) ? "sgsr2_gpu" : "standby";
                break;
            case WL_FSR_BACKEND_FSR4_1_LITE_GPU:
                ahb = "gpu_only";
                npu = wl_fsr412_lite_is_gpu_ready(p->fsr412_lite) ? "fsr412_lite_gpu" : "standby";
                break;
            case WL_FSR_BACKEND_FSR4_1_LITE_NPU:
            default:
                ahb = p->vk.has_ext_ahb ? "zc" : "staging";
                npu = p->fsr412_lite ? wl_fsr412_lite_npu_state(p->fsr412_lite) : "standby";
                break;
        }
    }
    if (out_ahb) *out_ahb = ahb;
    if (out_npu_state) *out_npu_state = npu;
}

static int run_fsr3_gpu_safe(WlFsr4Pipeline *p, VkCommandBuffer cb,
                             const WlFsr4FrameDesc *frame,
                             VkImage src_img, VkFormat src_fmt, VkImageLayout src_lay,
                             uint32_t rw, uint32_t rh, uint32_t cw, uint32_t ch,
                             VkImage dep_img, VkFormat dep_fmt,
                             VkImage mv_img, VkFormat mv_fmt,
                             VkImage dst_img, VkImageLayout dst_lay, uint32_t ow, uint32_t oh,
                             float sharpness,
                             int is_fallback, const char *fallback_tag, const char *fallback_reason,
                             WlFsrDispatchResult *res) {
    if (!p->fsr3_gpu_tried) {
        p->fsr3_gpu_tried = 1;
        p->fsr3_gpu = wl_fsr3_gpu_create(&p->vk, resolve_fsr4_dir());
    }
    if (p->fsr3_gpu) {
        const char *f3_reason = NULL;
        uint32_t gpu_us = 0u;
        uint64_t dispatches = 0u;
        int f3_rc = wl_fsr3_gpu_dispatch(p->fsr3_gpu, cb, frame,
                                         src_img, src_fmt, cw, ch,
                                         dep_img, dep_fmt,
                                         mv_img, mv_fmt,
                                         dst_img, ow, oh,
                                         sharpness,
                                         &gpu_us, &dispatches, &f3_reason);
        if (f3_rc == 2) {
            res->rc = 2;
            res->npu_used = 0;
            res->fallback_used = is_fallback;
            res->htp_us = 0u;
            res->gpu_us = gpu_us;
            res->dispatches = dispatches;
            res->backend_tag = fallback_tag ? fallback_tag : (is_fallback ? "FSR3.1-GPU (fallback)" : "FSR3.1-GPU");
            res->reason = fallback_reason ? fallback_reason : (f3_reason ? f3_reason : "ok_fsr3_gpu");
            return 2;
        }
        res->reason = f3_reason ? f3_reason : "fsr3_gpu_fallback";
    } else {
        res->reason = "missing_fsr3_shaders";
    }
    record_blit_fallback(p, cb, src_img, src_lay, rw, rh, dst_img, dst_lay, ow, oh);
    res->rc = 1;
    res->npu_used = 0;
    res->fallback_used = 1;
    res->backend_tag = "Blit (fallback)";
    return 1;
}

static int run_fsr412_lite(WlFsr4Pipeline *p, VkCommandBuffer cb,
                           const WlFsr4FrameDesc *frame,
                           VkImage src_img, VkFormat src_fmt, uint32_t cw, uint32_t ch,
                           VkImage dep_img, VkFormat dep_fmt,
                           VkImage mv_img, VkFormat mv_fmt,
                           VkImage exp_img, VkFormat exp_fmt,
                           VkImage dst_img, VkFormat dst_fmt, VkImageUsageFlags dst_usage,
                           uint32_t ow, uint32_t oh,
                           int use_npu, int npu_sync, float sharpness,
                           WlFsrDispatchResult *res) {
    if (!p->fsr412_lite_tried) {
        p->fsr412_lite_tried = 1;
        p->fsr412_lite = wl_fsr412_lite_create(&p->vk, resolve_fsr4_dir(), resolve_power_mode());
    }
    if (!p->fsr412_lite) {
        res->reason = "missing_fsr412_lite";
        return 0;
    }
    int used_npu = 0;
    uint32_t gpu_us = 0u, htp_us = 0u;
    uint64_t dispatches = 0u;
    const char *reason = NULL;
    int rc = wl_fsr412_lite_dispatch(p->fsr412_lite, cb, frame,
                                     src_img, src_fmt, cw, ch,
                                     dep_img, dep_fmt,
                                     mv_img, mv_fmt,
                                     exp_img, exp_fmt,
                                     dst_img, dst_fmt, dst_usage, ow, oh,
                                     use_npu, npu_sync, sharpness,
                                     &used_npu, &gpu_us, &htp_us, &dispatches, &reason);
    if (rc == 2) {
        res->rc = 2;
        res->npu_used = used_npu;
        res->fallback_used = (use_npu && !used_npu);
        res->gpu_us = gpu_us;
        res->htp_us = htp_us;
        res->dispatches = dispatches;
        if (used_npu) {
            res->backend_tag = "FSR4.1-Lite-NPU";
        } else if (use_npu) {
            res->backend_tag = "FSR4.1-Lite-GPU (NPU warmup)";
        } else {
            res->backend_tag = "FSR4.1-Lite-GPU";
        }
        res->reason = reason ? reason : (used_npu ? "ok_fsr412_lite_npu" : "ok_fsr412_lite_gpu");
        return 2;
    }
    res->reason = reason ? reason : "fsr412_lite_unavailable";
    return 0;
}

int wl_fsr4_pipe_dispatch(WlFsr4Pipeline *p, VkCommandBuffer cb,
                          const WlFsr4FrameDesc *frame,
                          const WlFsrDispatchConfig *cfg,
                          WlFsrDispatchResult *out_res) {
    WlFsrDispatchResult local_res;
    memset(&local_res, 0, sizeof local_res);
    local_res.backend_tag = "Off";
    WlFsrDispatchResult *res = out_res ? out_res : &local_res;
    memset(res, 0, sizeof *res);

    if (!p || !frame || !cb) return 0;

    VkImage src_img = (VkImage)(uintptr_t)frame->color.vk_image;
    VkImage dep_img = (VkImage)(uintptr_t)frame->depth.vk_image;
    VkImage mv_img  = (VkImage)(uintptr_t)frame->motion.vk_image;
    VkImage exp_img = (VkImage)(uintptr_t)frame->exposure.vk_image;
    VkImage dst_img = (VkImage)(uintptr_t)frame->output.vk_image;
    if (!src_img || !dst_img) return 0;

    uint32_t rw = frame->render_w, rh = frame->render_h;
    uint32_t ow = frame->output_w, oh = frame->output_h;
    VkFormat src_fmt = (VkFormat)frame->color.vk_format;
    VkFormat dep_fmt = (VkFormat)frame->depth.vk_format;
    VkFormat mv_fmt  = (VkFormat)frame->motion.vk_format;
    VkFormat exp_fmt = (VkFormat)frame->exposure.vk_format;
    VkFormat dst_fmt = (VkFormat)frame->output.vk_format;
    VkImageUsageFlags dst_usage = 0u;
    if (!rw || !rh || src_fmt == VK_FORMAT_UNDEFINED) {
        uint32_t w = 0, h = 0; VkFormat f = VK_FORMAT_UNDEFINED;
        if (wl_fsr4_lookup_image_info(p->vk.device, src_img, &f, &w, &h, NULL)) {
            if (!rw) rw = w;
            if (!rh) rh = h;
            if (src_fmt == VK_FORMAT_UNDEFINED) src_fmt = f;
        }
    }
    {
        uint32_t w = 0, h = 0; VkFormat f = VK_FORMAT_UNDEFINED; VkImageUsageFlags u = 0u;
        if (wl_fsr4_lookup_image_info(p->vk.device, dst_img, &f, &w, &h, &u)) {
            if (!ow) ow = w;
            if (!oh) oh = h;
            if (dst_fmt == VK_FORMAT_UNDEFINED) dst_fmt = f;
            dst_usage = u;
        }
    }
    if (dep_img && dep_fmt == VK_FORMAT_UNDEFINED) {
        wl_fsr4_lookup_image_info(p->vk.device, dep_img, &dep_fmt, NULL, NULL, NULL);
    }
    if (mv_img && mv_fmt == VK_FORMAT_UNDEFINED) {
        wl_fsr4_lookup_image_info(p->vk.device, mv_img, &mv_fmt, NULL, NULL, NULL);
    }
    if (exp_img && exp_fmt == VK_FORMAT_UNDEFINED) {
        wl_fsr4_lookup_image_info(p->vk.device, exp_img, &exp_fmt, NULL, NULL, NULL);
    }
    if (!rw || !rh || !ow || !oh) return 0;

    VkImageLayout src_lay = frame->color.vk_layout ? (VkImageLayout)frame->color.vk_layout : VK_IMAGE_LAYOUT_GENERAL;
    VkImageLayout dst_lay = frame->output.vk_layout ? (VkImageLayout)frame->output.vk_layout : VK_IMAGE_LAYOUT_GENERAL;

    int force_bypass = cfg ? cfg->force_bypass : 0;
    int backend      = cfg ? cfg->backend : WL_FSR_BACKEND_FSR4_1_LITE_GPU;
    int npu_sync     = cfg ? cfg->npu_sync : 0;
    float sharpness  = (cfg && cfg->sharpness >= 0.0f) ? cfg->sharpness
                     : ((frame->flags & WLFSR4_FLAG_SHARPEN) ? frame->sharpness : 0.55f);
    if (sharpness < 0.0f) sharpness = 0.0f;
    if (sharpness > 1.0f) sharpness = 1.0f;

    // Normalize any legacy backend ID to our 4 supported modes
    if (backend != WL_FSR_BACKEND_FSR3_GPU &&
        backend != WL_FSR_BACKEND_SGSR2_GPU &&
        backend != WL_FSR_BACKEND_FSR4_1_LITE_NPU &&
        backend != WL_FSR_BACKEND_FSR4_1_LITE_GPU) {
        backend = (backend == WL_FSR_BACKEND_FSR4_0_NPU || backend == WL_FSR_BACKEND_FSR4_1_FULL_NPU)
                  ? WL_FSR_BACKEND_FSR4_1_LITE_NPU
                  : (backend == WL_FSR_BACKEND_FSR4_1_FULL_GPU ? WL_FSR_BACKEND_FSR4_1_LITE_GPU
                                                                : WL_FSR_BACKEND_FSR3_GPU);
    }

    // Live OFF switch from Winlator's in-game left sidebar
    if (force_bypass) {
        record_blit_fallback(p, cb, src_img, src_lay, rw, rh, dst_img, dst_lay, ow, oh);
        res->rc = 1;
        res->backend_tag = "Off";
        res->reason = "bypass_off";
        return 1;
    }

    // Handle live backend switching with clean history reset (no ghost frames on mode change)
    if (p->last_engine >= 0 && p->last_engine != backend) {
        F4_LOGI("Live backend switch: %s -> %s",
                backend_display_name(p->last_engine), backend_display_name(backend));
        wl_fsr3_gpu_reset(p->fsr3_gpu);
        wl_sgsr2_gpu_reset(p->sgsr2_gpu);
        wl_fsr412_lite_reset(p->fsr412_lite);
    }
    p->last_engine = backend;

    // Resolve color backing texture dimensions once for all backends
    uint32_t cw = frame->color.width ? frame->color.width : rw;
    uint32_t ch = frame->color.height ? frame->color.height : rh;
    if (cw < rw || ch < rh) {
        uint32_t img_w = 0, img_h = 0;
        if (wl_fsr4_lookup_image_info(p->vk.device, src_img, NULL, &img_w, &img_h, NULL)) {
            if (img_w >= rw) cw = img_w;
            if (img_h >= rh) ch = img_h;
        }
    }

    // 1. FSR 3.1 (GPU)
    if (backend == WL_FSR_BACKEND_FSR3_GPU) {
        return run_fsr3_gpu_safe(p, cb, frame, src_img, src_fmt, src_lay, rw, rh, cw, ch,
                                 dep_img, dep_fmt, mv_img, mv_fmt, dst_img, dst_lay, ow, oh,
                                 sharpness, 0, "FSR3.1-GPU", NULL, res);
    }

    // 2. Snapdragon GSR 2 (Adreno GPU) -> safe fallback to FSR 3.1
    if (backend == WL_FSR_BACKEND_SGSR2_GPU) {
        if (!p->sgsr2_gpu_tried) {
            p->sgsr2_gpu_tried = 1;
            p->sgsr2_gpu = wl_sgsr2_gpu_create(&p->vk, resolve_fsr4_dir());
        }
        if (p->sgsr2_gpu && src_fmt != VK_FORMAT_UNDEFINED) {
            uint32_t gpu_us = 0u;
            uint64_t disps = 0u;
            const char *s2_reason = NULL;
            if (wl_sgsr2_gpu_dispatch(p->sgsr2_gpu, cb, frame,
                                      src_img, src_fmt, cw, ch,
                                      dep_img, dep_fmt, mv_img, mv_fmt,
                                      dst_img, ow, oh, sharpness,
                                      &gpu_us, &disps, &s2_reason) == 2) {
                res->rc = 2;
                res->npu_used = 0;
                res->fallback_used = 0;
                res->gpu_us = gpu_us;
                res->htp_us = 0u;
                res->dispatches = disps;
                res->backend_tag = "SGSR2-Adreno";
                res->reason = s2_reason ? s2_reason : "ok_sgsr2";
                return 2;
            }
        }
        return run_fsr3_gpu_safe(p, cb, frame, src_img, src_fmt, src_lay, rw, rh, cw, ch,
                                 dep_img, dep_fmt, mv_img, mv_fmt, dst_img, dst_lay, ow, oh,
                                 sharpness, 1, "FSR3.1-GPU (SGSR2 fallback)", "sgsr2_unavailable", res);
    }

    // 3. FSR 4.1.2 Lite (Hexagon HTP NPU) -> Lite GPU during warmup -> FSR 3.1 GPU
    if (backend == WL_FSR_BACKEND_FSR4_1_LITE_NPU) {
        if (run_fsr412_lite(p, cb, frame, src_img, src_fmt, cw, ch,
                            dep_img, dep_fmt, mv_img, mv_fmt, exp_img, exp_fmt,
                            dst_img, dst_fmt, dst_usage, ow, oh,
                            1 /* NPU */, npu_sync, sharpness, res) == 2) {
            return 2;
        }
        return run_fsr3_gpu_safe(p, cb, frame, src_img, src_fmt, src_lay, rw, rh, cw, ch,
                                 dep_img, dep_fmt, mv_img, mv_fmt, dst_img, dst_lay, ow, oh,
                                 sharpness, 1, "FSR3.1-GPU (fallback)", res->reason, res);
    }

    // 4. FSR 4.1.2 Lite (Adreno GPU DP4a) -> safe fallback to FSR 3.1 GPU
    if (run_fsr412_lite(p, cb, frame, src_img, src_fmt, cw, ch,
                        dep_img, dep_fmt, mv_img, mv_fmt, exp_img, exp_fmt,
                        dst_img, dst_fmt, dst_usage, ow, oh,
                        0 /* GPU */, 0, sharpness, res) == 2) {
        return 2;
    }
    return run_fsr3_gpu_safe(p, cb, frame, src_img, src_fmt, src_lay, rw, rh, cw, ch,
                             dep_img, dep_fmt, mv_img, mv_fmt, dst_img, dst_lay, ow, oh,
                             sharpness, 1, "FSR3.1-GPU (fallback)", res->reason, res);
}
