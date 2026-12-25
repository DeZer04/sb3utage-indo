#include "gx/gx_thread.hpp"
#include "imgui.hpp"

#include <imgui_internal.h>

#include <cstddef>
#include <cstdlib>
#include <cmath>
#include <filesystem>
#include <string>
#include <vector>

#include <webgpu/webgpu_cpp.h>
#include <SDL3/SDL_events.h>
#include <SDL3/SDL_render.h>

#include "fs_helper.hpp"
#include "internal.hpp"
#include "recorder.hpp"
#include "webgpu/gpu.hpp"
#include "window.hpp"

#define IMGUI_IMPL_WEBGPU_BACKEND_DAWN
#include "backends/imgui_impl_sdl3.h"
#include "backends/imgui_impl_sdlrenderer3.h"
#include "backends/imgui_impl_wgpu.h"
#include "tracy/Tracy.hpp"

namespace aurora::imgui {
static float g_scale;
static std::string g_imguiLog{};
static bool g_useSdlRenderer = false;
// Set once ImGui::Render() has produced this frame's draw data. Interpolation encodes up to four
// ImGui passes per frame, and every one of them used to rebuild the draw lists from scratch.
static bool g_frameDataBuilt = false;

// The draws that go into a recording as well (aurora_imgui_recorded_list): filled by the game thread inside the ImGui
// frame, drawn by the frame worker, begun again with the next ImGui frame.
static ImDrawList* g_recorded = nullptr;
static bool g_recordedOpen = false;
static bool g_recordedMapped = false;
static ImVec4 g_recordedPicture;

static std::vector<SDL_Texture*> g_sdlTextures;
static std::vector<wgpu::Texture> g_wgpuTextures;

void remove_legacy_ini_file(const char* basePath) noexcept {
  if (basePath == nullptr || *basePath == '\0') {
    return;
  }

  std::error_code ec;
  std::filesystem::remove(fs_path_from_string(basePath) / "imgui.ini", ec);
}

// The runtime's performance overlay fonts (settings_overlay.cpp finds them by name): Roboto Medium from
// the app's assets (SDL reads the APK there), baked large so the overlay draws it scaled down and sharp.
// The default font stays first, so every other window is unchanged. Without the file nothing is added.
#ifdef _WIN32
// The PC menu writes 固有奥義 as the game does: these four characters from a font Windows brings along, into the font
// added last. Without one (Wine) the menu writes the word in letters (pc_menu.cpp Kanji).
static void add_kanji(ImGuiIO& io, float pixels, float density) noexcept {
  static const ImWchar kSkill[] = {0x56FA, 0x56FA, 0x6709, 0x6709, 0x5965, 0x5965, 0x7FA9, 0x7FA9, 0};
  const char* windows = std::getenv("SystemRoot");
  if (windows == nullptr) return;
  for (const char* file : {"YuGothM.ttc", "meiryo.ttc", "msgothic.ttc"}) {
    size_t size = 0;
    void* data = ImFileLoadToMemory((std::string{windows} + "\\Fonts\\" + file).c_str(), "rb", &size);
    if (data == nullptr) continue;
    ImFontConfig config;
    config.FontDataOwnedByAtlas = true;
    config.MergeMode = true;
    config.RasterizerDensity = density;
    io.Fonts->AddFontFromMemoryTTF(data, static_cast<int>(size), pixels, &config, kSkill);
    return;
  }
}
#else
static void add_kanji(ImGuiIO&, float, float) noexcept {}
#endif

static void add_overlay_fonts(ImGuiIO& io) noexcept {
  io.Fonts->AddFontDefault();
  add_kanji(io, 13.0f, 3.0f);  // drawn up to about three times as large
  static const ImWchar kDigits[] = {0x0020, 0x0020, 0x002D, 0x002D, 0x0030, 0x0039, 0x0046, 0x0046,
                                    0x0050, 0x0050, 0x0053, 0x0053, 0};
  const auto add = [&io](const char* name, float pixels, const ImWchar* ranges) {
    size_t size = 0;
    void* data = ImFileLoadToMemory("fonts/Roboto-Medium.ttf", "rb", &size);
    if (data == nullptr || size == 0) {
      if (data != nullptr) IM_FREE(data);
      return false;
    }
    ImFontConfig config;
    config.FontDataOwnedByAtlas = true;
    config.OversampleH = 2;
    config.OversampleV = 1;
    ImFormatString(config.Name, IM_ARRAYSIZE(config.Name), "%s", name);
    return io.Fonts->AddFontFromMemoryTTF(data, static_cast<int>(size), pixels, &config, ranges) != nullptr;
  };
  if (add("BasaraOverlay", 40.0f, io.Fonts->GetGlyphRangesDefault())) {
    add_kanji(io, 40.0f, 1.0f);
    add("BasaraOverlayDigits", 96.0f, kDigits);
  }
}

void create_context() noexcept {
  IMGUI_CHECKVERSION();
  ImGui::CreateContext();
  ImGuiIO& io = ImGui::GetIO();
  io.ConfigFlags |= ImGuiConfigFlags_NavEnableGamepad;
  remove_legacy_ini_file(g_config.userPath);
  remove_legacy_ini_file(g_config.cachePath);
  g_imguiLog = std::string{g_config.cachePath} + "/imgui.log";
  io.IniFilename = nullptr;
  io.LogFilename = g_imguiLog.c_str();
  ImGui::LoadIniSettingsFromMemory("", 0);
  io.WantSaveIniSettings = false;
  add_overlay_fonts(io);
}

void initialize() noexcept {
  ZoneScoped;
  SDL_Renderer* renderer = window::get_sdl_renderer();
  ImGui_ImplSDL3_InitForSDLRenderer(window::get_sdl_window(), renderer);
  g_useSdlRenderer = renderer != nullptr;
  if (g_useSdlRenderer) {
    ImGui_ImplSDLRenderer3_Init(renderer);
  } else {
    ImGui_ImplWGPU_InitInfo info;
    info.Device = webgpu::g_device.Get();
    info.RenderTargetFormat = static_cast<WGPUTextureFormat>(webgpu::g_graphicsConfig.surfaceConfiguration.format);
    // Interpolation records up to four ImGui passes in one command buffer, so keep three logical
    // frames of renderer resources to stop them overwriting each other's vertex/index buffers. The
    // recorder's pass (render_recorded) is a fifth one while it runs.
    info.NumFramesInFlight = 15;
    ImGui_ImplWGPU_Init(&info);
  }
}

void shutdown() noexcept {
  ZoneScoped;
  if (g_recorded != nullptr) {
    IM_DELETE(g_recorded);
    g_recorded = nullptr;
  }
  g_recordedOpen = false;
  // Startup can fail before either backend initializes. A context alone does
  // not mean its renderer/platform backend owns resources to release.
  if (ImGui::GetCurrentContext() != nullptr) {
    ImGuiIO& io = ImGui::GetIO();
    if (io.BackendRendererUserData != nullptr) {
      if (g_useSdlRenderer) {
        ImGui_ImplSDLRenderer3_Shutdown();
      } else {
        ImGui_ImplWGPU_Shutdown();
      }
    }
    if (io.BackendPlatformUserData != nullptr) {
      ImGui_ImplSDL3_Shutdown();
    }
    ImGui::DestroyContext();
  }
  for (const auto& texture : g_sdlTextures) {
    SDL_DestroyTexture(texture);
  }
  g_sdlTextures.clear();
  g_wgpuTextures.clear();
  g_useSdlRenderer = false;
  g_scale = 0.f;
  g_frameDataBuilt = false;
}

void process_event(const SDL_Event& event) noexcept {
  auto renderEvent = event;
  if (g_useSdlRenderer) {
    if (SDL_Renderer* renderer = window::get_sdl_renderer()) {
      SDL_ConvertEventToRenderCoordinates(renderer, &renderEvent);
    }
  }
  ImGui_ImplSDL3_ProcessEvent(&renderEvent);
}

bool wants_capture_event(const SDL_Event& event) noexcept {
  if (ImGui::GetCurrentContext() == nullptr) {
    return false;
  }

  const ImGuiIO& io = ImGui::GetIO();
  switch (event.type) {
  case SDL_EVENT_MOUSE_MOTION:
  case SDL_EVENT_MOUSE_BUTTON_DOWN:
  case SDL_EVENT_MOUSE_BUTTON_UP:
  case SDL_EVENT_MOUSE_WHEEL:
  case SDL_EVENT_FINGER_DOWN:
  case SDL_EVENT_FINGER_MOTION:
  case SDL_EVENT_FINGER_UP:
  case SDL_EVENT_FINGER_CANCELED:
    return io.WantCaptureMouse;
  case SDL_EVENT_KEY_DOWN:
  case SDL_EVENT_KEY_UP:
  case SDL_EVENT_TEXT_INPUT:
    return io.WantCaptureKeyboard || io.WantTextInput;
  default:
    return false;
  }
}

void new_frame(const AuroraWindowSize& size) noexcept {
  ZoneScoped;
  ImVec2 framebufferScale{
      size.width > 0 ? static_cast<float>(size.native_fb_width) / static_cast<float>(size.width) : 1.0f,
      size.height > 0 ? static_cast<float>(size.native_fb_height) / static_cast<float>(size.height) : 1.0f,
  };
  ImVec2 displaySize{static_cast<float>(size.width), static_cast<float>(size.height)};

  if (g_useSdlRenderer) {
    if (SDL_Renderer* renderer = window::get_sdl_renderer()) {
      float renderScaleX = 1.0f;
      float renderScaleY = 1.0f;
      SDL_GetRenderScale(renderer, &renderScaleX, &renderScaleY);
      if (renderScaleX > 0.0f && renderScaleY > 0.0f &&
          (std::fabs(renderScaleX - 1.0f) > 0.0001f || std::fabs(renderScaleY - 1.0f) > 0.0001f)) {
        int outputWidth = static_cast<int>(size.native_fb_width);
        int outputHeight = static_cast<int>(size.native_fb_height);
        SDL_GetRenderOutputSize(renderer, &outputWidth, &outputHeight);
        displaySize = {
            static_cast<float>(outputWidth) / renderScaleX,
            static_cast<float>(outputHeight) / renderScaleY,
        };
        framebufferScale = {renderScaleX, renderScaleY};
      }
    }
    ImGui_ImplSDLRenderer3_NewFrame();
    g_scale = size.scale;
  } else {
    if (g_scale != size.scale || !ImGui::GetIO().Fonts->IsBuilt()) {
      std::lock_guard gpuLock(aurora::renderer_gpu_mutex());
      if (g_scale != size.scale) {
        if (g_scale > 0.f) {
          ImGui_ImplWGPU_CreateDeviceObjects();
        }
        g_scale = size.scale;
      }
      if (!ImGui::GetIO().Fonts->IsBuilt()) {
        ImGui_ImplWGPU_CreateDeviceObjects();
      }
    }
    ImGui_ImplWGPU_NewFrame();
  }
  ImGui_ImplSDL3_NewFrame();

  ImGuiIO& io = ImGui::GetIO();
  io.DisplayFramebufferScale = framebufferScale;
  ImGui::GetIO().DisplaySize = displaySize;
  ImGui::NewFrame();
  g_frameDataBuilt = false;
  g_recordedOpen = false;
}

void render_frame_data() noexcept {
  ZoneScoped;
  if (g_frameDataBuilt) {
    return;
  }
  ImGui::Render();
  auto* data = ImGui::GetDrawData();
  data->FramebufferScale = ImGui::GetIO().DisplayFramebufferScale;
  g_frameDataBuilt = true;
}

void render(const wgpu::RenderPassEncoder& pass) noexcept {
  ZoneScoped;
  render_frame_data();

  auto* data = ImGui::GetDrawData();
  if (g_useSdlRenderer) {
    SDL_Renderer* renderer = window::get_sdl_renderer();
    SDL_RenderClear(renderer);
    ImGui_ImplSDLRenderer3_RenderDrawData(data, renderer);
    SDL_RenderPresent(renderer);
  } else {
    pass.PushDebugGroup("Aurora: Dear Imgui");
    ImGui_ImplWGPU_RenderDrawData(data, pass.Get());
    pass.PopDebugGroup();
  }
}

static ImDrawList* recorded_list(const ImVec4& picture) noexcept {
  const ImGuiContext* context = ImGui::GetCurrentContext();
  if (context == nullptr || !context->WithinFrameScope || g_useSdlRenderer || !recorder::active() || picture.z <= 0.f ||
      picture.w <= 0.f) {
    return nullptr;
  }
  if (g_recorded == nullptr) {
    g_recorded = IM_NEW(ImDrawList)(ImGui::GetDrawListSharedData());
  }
  if (!g_recordedOpen) {
    g_recorded->_ResetForNewFrame();
    g_recorded->PushTextureID(ImGui::GetIO().Fonts->TexID);
    g_recorded->PushClipRectFullScreen();
    g_recordedOpen = true;
    g_recordedMapped = false;
  }
  g_recordedPicture = picture;
  return g_recorded;
}

bool has_recorded() noexcept {
  return g_recordedOpen && g_recorded != nullptr && g_recorded->IdxBuffer.Size != 0;
}

void render_recorded(const wgpu::RenderPassEncoder& pass, uint32_t width, uint32_t height) noexcept {
  render_frame_data();
  const auto* screen = ImGui::GetDrawData();
  if (!has_recorded() || screen == nullptr || screen->DisplaySize.x <= 0.f || screen->DisplaySize.y <= 0.f) {
    return;
  }
  const ImVec2 display = screen->DisplaySize;
  if (!g_recordedMapped) {
    // The picture's part of the display over all of it: the renderer has one uniform buffer, written before the
    // commands run, so this pass must have the same display area as the screen's.
    const ImVec2 scale{display.x / g_recordedPicture.z, display.y / g_recordedPicture.w};
    for (auto& v : g_recorded->VtxBuffer) {
      v.pos.x = screen->DisplayPos.x + (v.pos.x - screen->DisplayPos.x - g_recordedPicture.x) * scale.x;
      v.pos.y = screen->DisplayPos.y + (v.pos.y - screen->DisplayPos.y - g_recordedPicture.y) * scale.y;
    }
    for (auto& cmd : g_recorded->CmdBuffer) {
      cmd.ClipRect = {screen->DisplayPos.x, screen->DisplayPos.y, screen->DisplayPos.x + display.x,
                      screen->DisplayPos.y + display.y};
    }
    g_recordedMapped = true;
  }
  ImDrawData data;
  data.Valid = true;
  data.DisplayPos = screen->DisplayPos;
  data.DisplaySize = display;
  data.FramebufferScale = {static_cast<float>(width) / display.x, static_cast<float>(height) / display.y};
  data.CmdLists.push_back(g_recorded);
  data.CmdListsCount = 1;
  data.TotalVtxCount = g_recorded->VtxBuffer.Size;
  data.TotalIdxCount = g_recorded->IdxBuffer.Size;
  ImGui_ImplWGPU_RenderDrawData(&data, pass.Get());
}

ImTextureID add_texture(uint32_t width, uint32_t height, const uint8_t* data) noexcept {
  if (SDL_Renderer* renderer = window::get_sdl_renderer()) {
    SDL_Texture* texture = SDL_CreateTexture(renderer, SDL_PIXELFORMAT_RGBA32, SDL_TEXTUREACCESS_STATIC, width, height);
    SDL_UpdateTexture(texture, nullptr, data, width * 4);
    SDL_SetTextureScaleMode(texture, SDL_SCALEMODE_LINEAR);
    g_sdlTextures.push_back(texture);
    return reinterpret_cast<ImTextureID>(texture);
  }
  const wgpu::Extent3D size{
      .width = width,
      .height = height,
      .depthOrArrayLayers = 1,
  };
  const wgpu::TextureDescriptor textureDescriptor{
      .label = "imgui texture",
      .usage = wgpu::TextureUsage::TextureBinding | wgpu::TextureUsage::CopyDst,
      .dimension = wgpu::TextureDimension::e2D,
      .size = size,
      .format = wgpu::TextureFormat::RGBA8Unorm,
      .mipLevelCount = 1,
      .sampleCount = 1,
  };
  const wgpu::TextureViewDescriptor textureViewDescriptor{
      .label = "imgui texture view",
      .format = wgpu::TextureFormat::RGBA8Unorm,
      .dimension = wgpu::TextureViewDimension::e2D,
      .mipLevelCount = WGPU_MIP_LEVEL_COUNT_UNDEFINED,
      .arrayLayerCount = WGPU_ARRAY_LAYER_COUNT_UNDEFINED,
  };
  auto texture = webgpu::g_device.CreateTexture(&textureDescriptor);
  auto textureView = texture.CreateView(&textureViewDescriptor);
  {
    const wgpu::TexelCopyTextureInfo dstView{
        .texture = texture,
    };
    const wgpu::TexelCopyBufferLayout dataLayout{
        .bytesPerRow = 4 * width,
        .rowsPerImage = height,
    };
    webgpu::g_queue.WriteTexture(&dstView, data, width * height * 4, &dataLayout, &size);
  }
  g_wgpuTextures.push_back(texture);
  return reinterpret_cast<ImTextureID>(textureView.MoveToCHandle());
}
} // namespace aurora::imgui

// C bindings
extern "C" {
ImTextureID aurora_imgui_add_texture(uint32_t width, uint32_t height, const void* rgba8) {
  AURORA_GX_SYNC(Other);
  return aurora::imgui::add_texture(width, height, static_cast<const uint8_t*>(rgba8));
}

ImDrawList* aurora_imgui_recorded_list(float left, float top, float width, float height) {
  return aurora::imgui::recorded_list({left, top, width, height});
}
}
