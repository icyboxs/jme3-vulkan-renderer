> **English version of [`TECHNICAL_DOC.md`](TECHNICAL_DOC.md).**

> **Standalone project note**: This project is a standalone Gradle project extracted from the jMonkeyEngine repository, built against jme3-core:3.10.0-beta3, published as `io.github.icyboxs:jme3-lwjgl3-vulkan` (binary jar, no sources published). The window context is implemented by `com.jme3.renderer.vulkan.window.VulkanContext` (the old class `LwjglVulkanContext` is kept as a `@Deprecated` alias); `VulkanSystemDelegate`, `VulkanRuntimeOptions`, `VulkanBackend` and `VulkanLauncher` all live in `com.jme3.renderer.vulkan`; runtime options, property switches and standalone build instructions are in §34.

# Vulkan Rendering Backend Technical Documentation (jMonkeyEngine)

> **Module version**: jMonkeyEngine Vulkan backend `0.0.5` (matching jme3-core `3.10.0-beta3`, LWJGL `3.4.3`)  
> **API level**: Vulkan 1.2 (VK_API_VERSION_1_2) + `VK_KHR_dynamic_rendering`  
> **Window system**: SDL3 (`lwjgl-sdl`)  
> **Author**: icyboxs  
> 
> This document describes the implementation on the current `master` branch. Test baseline and verification methods are in §29 / §35 / §36.

---

## Table of Contents

1. [Overview](#1-overview)
2. [Module Dependencies and Build](#2-module-dependencies-and-build)
3. [Overall Architecture](#3-overall-architecture)
4. [VulkanRuntime Component Split](#4-vulkanruntime-component-split)
5. [Package Structure and Class Responsibilities](#5-package-structure-and-class-responsibilities)
6. [Core Rendering Pipeline Flow](#6-core-rendering-pipeline-flow)
7. [Vulkan Context and Device Initialization](#7-vulkan-context-and-device-initialization)
8. [Swapchain Management](#8-swapchain-management)
9. [Frame Loop and Synchronization Mechanism](#9-frame-loop-and-synchronization-mechanism)
10. [Command Buffer Management](#10-command-buffer-management)
11. [Shader Compilation and SPIR-V Reflection](#11-shader-compilation-and-spir-v-reflection)
12. [Pipeline State Management](#12-pipeline-state-management)
13. [Descriptor Binding System](#13-descriptor-binding-system)
14. [UBO System and Uniform Data Transfer](#14-ubo-system-and-uniform-data-transfer)
15. [Resource Management System](#15-resource-management-system)
16. [Material System](#16-material-system)
17. [Sampler Management](#17-sampler-management)
18. [Draw Command Queue and Sorting](#18-draw-command-queue-and-sorting)
19. [Frontend State Tracker](#19-frontend-state-tracker)
20. [Input System (SDL3)](#20-input-system-sdl3)
21. [Framebuffer and Offscreen Rendering](#21-framebuffer-and-offscreen-rendering)
22. [Fullscreen Pass](#22-fullscreen-pass)
23. [Compute Shader Support](#23-compute-shader-support)
24. [sRGB and Gamma Correction](#24-srgb-and-gamma-correction)
25. [Deferred Release Queue](#25-deferred-release-queue)
26. [Runtime Statistics](#26-runtime-statistics)
27. [Debugging and Validation Layers](#27-debugging-and-validation-layers)
28. [Platform Support and Native Libraries](#28-platform-support-and-native-libraries)
29. [Test Cases](#29-test-cases)
30. [Shader Resource Files](#30-shader-resource-files)
31. [Design Decisions and Trade-offs](#31-design-decisions-and-trade-offs)
32. [Architecture Refactoring Record (v3.10.0-SNAPSHOT)](#32-architecture-refactoring-record-v3100-snapshot)
33. [Device Capabilities and Data Mapping](#33-device-capabilities-and-data-mapping)
34. [Entry Points and Runtime Options](#34-entry-points-and-runtime-options)
35. [Compatibility Matrix](#35-compatibility-matrix)
36. [Documentation and Code Consistency](#36-documentation-and-code-consistency)
37. [Layer 3: per-object Instance Array Merging (autoInstance, off by default)](#37-layer-3-per-object-instance-array-merging-autoinstance-off-by-default)

**Appendices**:
- [Appendix A: Texture Format Mapping Table](#appendix-a-texture-format-mapping-table)
- [Appendix B: Vertex Attribute Location Mapping Table](#appendix-b-vertex-attribute-location-mapping-table)
- [Appendix C: Shader Variant System](#appendix-c-shader-variant-system)
- [Appendix D: Frame-level Descriptor Pool Growth Strategy](#appendix-d-frame-level-descriptor-pool-growth-strategy)
- [Appendix E: Key Interfaces](#appendix-e-key-interfaces)
- [Appendix F: Error Handling Strategy](#appendix-f-error-handling-strategy)
- [Appendix G: VulkanFrameInfo Structure](#appendix-g-vulkanframeinfo-structure)
- [Appendix H: Thread Model](#appendix-h-thread-model)
- [Appendix I: Performance Optimization Highlights](#appendix-i-performance-optimization-highlights)
- [Appendix J: Viewport and Scissor Rectangle State Management (ViewportScissorState)](#appendix-j-viewport-and-scissor-rectangle-state-management-viewportscissorstate)
- [Appendix K: Sparse Descriptor Set Binder (SparseSetBinder)](#appendix-k-sparse-descriptor-set-binder-sparsesetbinder)
- [Appendix L: Pipeline Layout Factory (PipelineLayoutFactory)](#appendix-l-pipeline-layout-factory-pipelinelayoutfactory)
- [Appendix M: Binding Plan Builder (BindingPlanBuilder)](#appendix-m-binding-plan-builder-bindingplanbuilder)
- [Appendix N: Plan-Driven Set Resolver (PlanDrivenSetResolver)](#appendix-n-plan-driven-set-resolver-plandrivensetresolver)

---

## 1. Overview

`jme3-lwjgl3-vulkan` is the **Vulkan rendering backend module** of the jMonkeyEngine (jME3) engine. It completely replaces the traditional OpenGL rendering path and implements the jME3 `Renderer` interface on top of the Vulkan 1.2 API, giving the engine modern low-overhead graphics API support.

### 1.1 Core Features

| Feature | Description |
|------|------|
| **Vulkan 1.2** | Based on the Vulkan 1.2 core API, using the Dynamic Rendering (KHR) extension |
| **SDL3 window system** | Uses SDL3 (`lwjgl-sdl`) to manage window lifetime and events |
| **SPIR-V reflection** | Automatically reflects shader resource bindings via SPIRV-Cross (spvc), including sampler array lengths |
| **Shaderc compilation** | Compiles GLSL source to SPIR-V bytecode at runtime |
| **VMA memory management** | Uses the Vulkan Memory Allocator to manage GPU memory uniformly |
| **Frame slot rotation** | Fence/Semaphore frame synchronization with MAX_FRAMES_IN_FLIGHT = 2 |
| **Layered descriptor cache** | Frequency-layer-based descriptor set binding optimization |
| **Deferred resource release** | Prevents resources from being destroyed while the GPU is still using them |
| **Dynamic Rendering** | No VkRenderPass creation; uses KHR_dynamic_rendering |
| **Complete five-stage graphics pipeline** | VS / TCS / TES / GS / FS; geometry and tessellation declared conditionally per device features |
| **Compute shader** | Supports compute shader dispatch and execution |
| **Main window MSAA** | With `AppSettings.setSamples(N)`, the default pass renders to a multisample attachment and resolves |
| **Layered disk cache** | Three-tier persistence of adapted GLSL, final SPIR-V and `VkPipelineCache`; reusable on cold start |
| **Per-task GPU timing** | `VkQueryPool` timestamp, `Caps.GpuTimerQuery` + `Renderer.getProfilingTime()` |
| **Dynamic mesh ring slot** | Neither `updateData` nor whole-buffer replacement rebuilds VMA resources every frame |

### 1.2 Core Differences from the OpenGL Backend

| Dimension | OpenGL backend | Vulkan backend |
|------|------------|------------|
| State model | Global hidden state machine | Explicit snapshot + stateless command building |
| Shader | GLSL compiled directly | GLSL -> SPIR-V -> VkShaderModule |
| Resource binding | glUniform / glBindTexture | DescriptorSet + SPIR-V reflection |
| Frame synchronization | glFinish / SwapBuffers | Semaphore + Fence rotation |
| Memory management | Implicit driver management | Explicit VMA allocation |
| Render pass | Framebuffer + RenderPass | Dynamic Rendering (no RenderPass) |
| Window system | GLFW (`jme3-lwjgl3`) | SDL3 (`lwjgl-sdl`) |
| Shader stages | Determined by the GL compiler chain of `jme3-lwjgl3` | VS/TCS/TES/GS/FS, declared in `Caps` per device features |

---

## 2. Module Dependencies and Build

### 2.1 Gradle Dependency Relationships

`build.gradle` is the only authoritative source (`jmeVersion = 3.10.0-beta3`, `lwjglVersion = 3.4.3`):

```
jme3-lwjgl3-vulkan
├── api: jme3-core          (jME3 engine core)
├── api: jme3-desktop       (desktop platform support)
├── api: jme3-lwjgl3        (LWJGL3 base bindings + SDL input implementation)
├── api: lwjgl (base)       (LWJGL core)
├── api: lwjgl-sdl          (SDL3 window/events/input)
├── api: lwjgl-vulkan       (Vulkan bindings)
├── api: lwjgl-shaderc      (Shaderc shader compilation)
├── api: lwjgl-spvc         (SPIRV-Cross reflection)
└── api: lwjgl-vma          (Vulkan Memory Allocator)
```

> Note: this module **no longer** depends on `lwjgl3-awt`, `lwjgl-glfw`, `lwjgl-jemalloc`,
> `lwjgl-opengl` or `lwjgl-openal`. The SDL3 input classes
> (`com.jme3.input.lwjgl.SdlMouseInput` / `SdlKeyInput` / `SdlJoystickInput`)
> come from the **jme3-lwjgl3** dependency and are not in this repository's sources.

### 2.2 Platforms Supported by Native Libraries

`runtimeOnly` declares the following platform variants of shaderc / spvc / vma
(`lwjgl-vulkan` additionally declares only macOS; Windows/Linux use the system loader):

| Platform | Architecture |
|------|------|
| Windows | x64, arm64 |
| Linux | x64, arm64 |
| macOS | x64 (Intel), arm64 (Apple Silicon, MoltenVK) |

> Windows x86 and Linux arm32 are not declared; `lwjgl` / `lwjgl-sdl` are managed by `lwjgl-bom`,
> with no additional native classifier specified.

### 2.3 Build Artifacts and Tasks

```groovy
group   = 'io.github.icyboxs'
version = findProperty('snapshotVersion') ?: '0.0.5'
publishedName = 'jme3-lwjgl3-vulkan'
// Jar: Automatic-Module-Name = io.github.icyboxs.jme3.vulkan
//      exclude **/*.java, **/*.kt, IDE metadata and logs; keep com/jme3/asset/Vulkan.cfg
// publish: sourcesJar / javadocJar are placeholder packages containing only LICENSE (binary release)
```

| Task | Purpose |
|------|------|
| `.\gradlew build` | Compile + unit tests (`options.release = 11`, `-Werror`) |
| `.\gradlew runVulkan "-Pexample=<main class>"` | Run a demo with the Vulkan backend (macOS automatically adds `-XstartOnFirstThread`) |
| `.\gradlew gpuSmoke` | Run 60 frames per demo in an isolated JVM, with validation layers forced on (§29.3) |
| `.\gradlew docCheck` | Assert that every class under `src/main/java` appears in this document (§36) |
| `.\gradlew publishToMavenLocal` | Publish locally; Central goes through `publishAggregationToCentralPortal` |

---

## 3. Overall Architecture

### 3.1 Architecture Layering Diagram

```
┌─────────────────────────────────────────────────────────────────┐
│                    jME3 Engine Core Layer (jme3-core)           │
│   Application → RenderManager → Renderer interface calls        │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│            Entry/Window Layer (com.jme3.renderer.vulkan.window) │
│   VulkanLauncher / VulkanSystemDelegate / VulkanBackend         │
│   → VulkanContext (WindowHost): SDL3 window, main loop, input   │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    Renderer Layer (VKRenderer)                  │
│   Implements Renderer → FrontendStateTracker → DrawQueue        │
│   (frontend state snapshot, draw collection, invalidation)      │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    Runtime Layer (VulkanRuntime)                │
│   Lifecycle │ Facade │ FrameLoop │ State                        │
│  (device management, resource coordination, frame drive, state) │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    Frame Drive Layer (VulkanFrameDriver)        │
│   Semaphore/Fence → Acquire → Record → Submit → Present         │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│            Command Recording Layer (DefaultFrameRecorder)       │
│   Barrier → Compute → BeginRendering → Draw → EndRendering      │
│   → Copy → Present Transition                                   │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    Execution Layer (DrawExecutor)               │
│   Pipeline bind → DescriptorSet write → Push Constant → Draw    │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    Vulkan Low Level (VkContext + LWJGL)         │
│   Instance → PhysicalDevice → Device → Queue → Swapchain        │
│   VMA Allocator → Shaderc → SPIRV-Cross                         │
└─────────────────────────────────────────────────────────────────┘
```

### 3.2 Core Design Principles

1. **Stateless command building**: every draw builds a `DrawCmd` from a complete `RendererStateSnapshot` snapshot, without relying on OpenGL-style residual global state
2. **SPIR-V driven reflection**: resource binding information in shaders is extracted automatically via SPIRV-Cross, with no need to maintain DescriptorSetLayout by hand
3. **Frame slot rotation synchronization**: a Fence/Semaphore mechanism with 2 frames in flight (MAX_FRAMES_IN_FLIGHT) achieves CPU-GPU parallelism
4. **Deferred resource release**: `VulkanDeferredReleaseQueue` ensures resources are only truly destroyed after the GPU no longer uses them
5. **Global cache deduplication**: VkShaderModule, VkPipeline, VkPipelineLayout and VkDescriptorSetLayout are all globally cached by hash to maximize reuse
6. **Window host abstraction**: the rest of the backend only depends on `WindowHost` (window handle/size/renderable state/title/Runtime/Renderer); `VulkanContext` extending `LwjglWindow` is merely an implementation detail (§34.1)
7. **Startup/runtime separation**: shader adaptation / SPIR-V / driver pipeline cache persistence solve cold start; at runtime only per-draw packing and binding are performed (§30.3.1, §34.4)

---

## 4. VulkanRuntime Component Split

`VulkanRuntime` adopts a **single state container + multi-component collaboration** architecture, splitting responsibilities into 5 independent components:

```
VulkanRuntime
  │
  ├─ VulkanRuntimeState (s)     ← unified state container holding references to all subsystems
  │   ├─ settings, window(SdlWindow), vk, rf
  │   ├─ meshManager, textureManager, frameBufferManager
  │   ├─ pipelineManager, shaderManager, samplerManager
  │   ├─ materialManager, materialDesc, bufferObjectManager
  │   ├─ descriptors, frameDesc[], commands, frameDriver
  │   ├─ renderTargetManager, deferredReleaseQueue
  │   ├─ stats (VulkanRuntimeStats)
  │   ├─ whiteTex / whiteCubeTex / white3DTex / whiteArrayTex
  │   ├─ vsync, mainFbSrgb, linearizeSrgbImages, defaultAnisotropicFilter
  │   ├─ mainSampleCount + mainMsaaColor[]/mainMsaaDepth[]  ← main window MSAA (§35.5)
  │   ├─ taskProfiler (GpuTaskProfiler)                     ← per-task GPU timing
  │   ├─ currentFrameSlot: int                ← current frame slot index
  │   ├─ reshapeRequested: AtomicBoolean      ← window resize flag
  │   ├─ angle: float, lastTimeNs: long       ← animation angle/timestamp
  │   └─ cleaningUp: AtomicBoolean            ← cleanup re-entrancy guard
  │
  ├─ VulkanRuntimeLifecycle       ← lifecycle management (init / cleanup / recreateSwapchain)
  ├─ VulkanRuntimeFacade          ← facade proxy layer (exposes resource access API)
  ├─ VulkanRuntimeFrameLoop       ← frame loop driver (renderFrame)
  └─ VulkanRuntimeStats           ← runtime stats counters
```

### 4.1 VulkanRuntimeLifecycle

Responsible for ordered initialization and reverse-order destruction of all subsystems:

```
init(windowHandle)
  ├─ 1. initWindow()                    → SdlWindow wrapper
  ├─ 2. initContextAndPassKey()         → VkContext + PassKey + SamplerManager
  │                                        + refreshDefaultPassKey() (incl. main window MSAA sample count)
  ├─ 3. initResources()                 → VkResourceFactory + MeshManager + TextureManager
  │                                        + FrameBufferManager + BufferObjectManager
  │                                        + createWhiteFallbacks() (2D/Cube/3D/Array fallback textures)
  ├─ 4. initDescriptorsAndMaterials()   → VulkanDescriptors + MaterialDescriptors
  │                                        + MaterialManager + FrameDescriptors[]
  ├─ 5. initPipelineAndCommands()       → VulkanShaders + PipelineManager + VulkanCommands
  └─ 6. initRenderTargetsAndFrameDriver() → RenderTargetManager + FrameDriver
                                            (VkContext.init has already created the VkPipelineCache and timestamp query pool)

cleanup()
  ├─ cleanupManagersAndCaches()         → destroy all resource managers + deferred release queue
  ├─ cleanupFrameAndTargets()           → destroy FrameDriver + Commands + RenderTargetManager
  ├─ cleanupShadersDescriptorsAndFactory() → destroy Shaders + Descriptors + ResourceFactory + SamplerManager
  └─ cleanupContextAndWindow()          → destroy VkContext (incl. persisting VkPipelineCache) + null out the Window reference
```

`recreateSwapchain()` first performs the `fbW/fbH > 0` and surface extent boundary checks (§8.3), then
`renderTargetManager.recreate()`, refreshes `defaultPassKey` and synchronizes the default PassKey of
`PipelineManager`, and finally `commands.ensureForSwapchain(imageCount)`.

### 4.2 VulkanRuntimeFacade

The facade proxy layer, providing `VKRenderer` with a unified resource access entry point:

| Method category | Example methods | Description |
|----------|----------|------|
| Mesh management | `getOrCreateMeshGpu()` / `destroyMeshGpu()` / `refreshMeshBuffers()` / `invalidateAllMeshGpu()` | Creation, refresh and destruction of GPU mesh resources |
| Instance buffer | `getOrCreateInstanceBuffer()` / `getDefaultVertexBuffer()` | Instanced vertex buffers |
| Texture management | `getOrCreateVkTexture()` / `invalidateVkTexture()` / `invalidateVkTextureByImage()` / `modifyTexture()` | Creation and invalidation of GPU texture resources |
| Fallback textures | `getWhiteTexture(imageViewType)` | 2D/Cube/3D/Array white fallbacks matching the sampler dimension |
| Sampler | `getOrCreateSampler()` / `chooseSamplerForTex0()` / `chooseSamplerForLight()` | Sampler creation and selection |
| Descriptor | `allocDescriptorSetByLayout()` / `writeSingleImageToSet()` / `writeSampledImageArray()` / `writeSingleBufferToSet()` | Descriptor set allocation and writes |
| Pipeline | `getOrCreatePipeline()` / `getPipelineUboLayout()` / `getPipelineBindingPlan()` / `getPipelinePushConstantLayout()` | Pipeline creation and layout queries |
| Compute pipeline | `getOrCreateComputePipeline()` / `getComputeBindingPlan()` / `getPipelineUboLayoutForCompute()` | Compute pipelines and binding plans |
| Framebuffer | `readFrameBuffer()` / `deleteFrameBuffer()` / `getPassKey()` | Framebuffer read, delete and PassKey validation (§21.6) |
| Internal attachments | `createInternalTexture()` / `createInternalDepthTexture()` / `createInternalMultisampleColor/Depth()` | MSAA / RenderBuffer without a `Texture` |
| Main window MSAA | `mainSampleCount()` / `getOrCreateMainMsaaColor/Depth()` / `destroyMainMsaaResources()` | Multisample attachments cached per frame slot |
| SSBO | `getOrCreateBufferObject()` / `updateBufferObjectData()` / `deleteBufferObject()` | Storage buffer object management |
| Storage descriptors | `writeStorageBufferToSet()` / `writeStorageImageToSet()` | Storage Buffer/Image descriptor writes |
| sRGB | `setMainFrameBufferSrgb()` / `setLinearizeSrgbImages()` | sRGB workflow control |

### 4.3 VulkanRuntimeFrameLoop

The frame loop driver, responsible for per-frame render scheduling:

```
renderFrame(tpf, recorder, clearColor)
  ├─ check cleanup flag → skip
  ├─ check reshapeRequested → trigger recreateSwapchain()
  ├─ update angle/time
  ├─ check framebuffer size → drop draws when size is zero
  ├─ build VulkanFrameInfo
  └─ frameDriver.renderOneFrame(commands, recorder, frameInfo)
      └─ returns NEEDS_SWAPCHAIN_RECREATE → set reshapeRequested
```

---

## 5. Package Structure and Class Responsibilities

### 5.1 Package Overview

```
com.jme3.renderer.vulkan/                # entry point, overall control and capability declaration
├── VKRenderer                          # Renderer + VkCommandRecorder implementation (constructor injection + rebind)
├── VulkanRuntime                       # runtime controller (state + lifecycle + facade + frameLoop)
├── VulkanRuntimeOptions                # property/environment variable parsing (§34.2)
├── VulkanBackend                       # programmatic embedding entry (createContext/Runtime/Renderer)
├── VulkanLauncher                      # command-line launcher (switch backend without changing app code)
├── VulkanSystemDelegate                # JmeDesktopSystem delegate (registers VulkanContext)
├── VulkanCaps                          # jME Caps/Limits mapping (§33)
├── VulkanDeviceLimits                  # immutable device capability snapshot
├── VkCommandRecorder                   # command recording interface
├── VkDebugFlags                        # compile-time/property debug switches (§27.3)
│
├── runtime/                            # runtime component split
│   ├── VulkanRuntimeState              # unified state container (manager private fields + getters)
│   ├── VulkanRuntimeLifecycle          # lifecycle (init/cleanup/recreateSwapchain)
│   ├── VulkanRuntimeFacade             # facade proxy (depends on manager interfaces)
│   ├── VulkanRuntimeFrameLoop          # frame loop driver
│   ├── VulkanRuntimeStats              # stats counters (§26)
│   └── GpuTaskProfiler                 # per-task GPU timestamp query pool (§31.5)
│
├── context/                            # Vulkan core objects
│   ├── VkContext                       # Instance/Device/Queue/Surface/VMA/PipelineCache
│   └── VkDeviceSelector                # physical device scoring, extension checks, queue families, depth format
│
├── window/                             # window and host contract
│   ├── VulkanContext                   # JmeContext implementation + SDL3 window/main loop/input
│   ├── SdlWindow                       # SDL window wrapper (handle/size/surface basis)
│   ├── WindowHost                      # minimal contract between backend and window (§34.1)
│   └── LwjglVulkanContext              # @Deprecated alias (extends VulkanContext)
│
├── render/                             # frame rendering and command execution
│   ├── VulkanFrameDriver               # Acquire/Submit/Present + Fence/Semaphore (§9)
│   ├── VulkanFrameInfo                 # single-frame read-only data packet
│   ├── VulkanCommands                  # CommandPool / per-image CommandBuffer
│   ├── VulkanDescriptors               # Per-Draw UBO management (§14)
│   ├── DefaultFrameRecorder            # record per RenderPass (§10.5)
│   ├── DrawExecutor                    # executes a single DrawCmd (incl. merge branch)
│   ├── DrawQueue                       # draw collection, per-target pass splitting, sorting (§18)
│   ├── SparseSetBinder                 # sparse descriptor set window binding
│   └── ViewportScissorState            # viewport/scissor state cache and Y flip
│
├── swapchain/                          # swapchain
│   └── VulkanSwapchain                 # create/recreate/destroy, layout tracking, present mode
│
├── shader/                             # shader compilation, adaptation and caching
│   ├── VulkanShaders                   # VkShaderModule cache + SPIR-V disk hit
│   ├── ShaderArtifact                  # module/spirv/sourceHash/stage
│   ├── ShaderStageSet                  # actual stage set of the graphics pipeline (VS/TCS/TES/GS/FS)
│   ├── ShaderSourceExtractor           # source extraction/caching/defines injection (incl. point sprite guard)
│   ├── VulkanShaderAdapter             # jME GLSL → Vulkan GLSL adaptation dispatch
│   ├── GlslToSpirv                     # Shaderc two-pass semantic compilation (OpenGL 4.5 / Vulkan 1.2)
│   ├── SpirvCrossGlsl                  # SPIR-V → normalized GLSL 450
│   ├── VulkanShaderNormalizer          # union UBO / sampler set / location / push constant
│   ├── UboDataPacker                   # generic jME Uniform → float[] packing
│   ├── ShaderAdapterDiskCache          # adaptation result disk cache (adapter-v5-*)
│   └── SpirvDiskCache                  # final SPIR-V disk cache (spv-v5-*)
│
├── pipeline/                           # pipeline keys and VkPipeline wrappers
│   ├── VulkanPipeline                  # VkPipeline + VkPipelineLayout
│   ├── VkPipelineKey                   # graphics pipeline state key (§12.1)
│   ├── VkComputePipelineKey            # compute pipeline key
│   ├── VkShaderKey                     # five-stage hash combination + variant
│   ├── VkVariantKey                    # hasColorMap/hasColor/hasLightMap
│   ├── PassKey                         # color attachment array/depth format/sample count
│   └── VkVertexInputInfo               # vertex input attributes (location/component/format)
│
├── reflection/                         # SPIR-V reflection and binding plan model
│   ├── SpirvReflector                  # multi-stage reflection merge (SPIRV-Cross)
│   ├── SpirvStageParser                # single-stage parsing (incl. array dimensions, push constant members)
│   ├── BindingMerger                   # (set,binding,type) merge
│   ├── VkReflectionManager             # reflection result cache
│   ├── VkReflectionResult              # bindings/uboMembers/pushConstants/stageInputs
│   ├── VkReflectionCacheKey            # reflection cache key
│   ├── PipelineDescriptorBindingPlan   # pipeline-level binding plan
│   ├── ParamBindingPlan                # parameter slot plan (BindingSlot)
│   ├── SetBindingPlan                  # set-level plan (entries/cacheClass/dynamic)
│   ├── BindingPlanEntry                # single binding (incl. kind/descriptorCount)
│   ├── DynamicBindingRef               # dynamic offset order reference
│   ├── CacheClass                      # MATERIAL/PER_FRAME/PER_DRAW/NONE
│   ├── VkPipelineLayoutSignature       # pipeline layout signature (incl. descriptorCount)
│   └── VkPushConstantRangeInfo         # push constant range
│
├── resource/                           # GPU resource factory and wrappers
│   ├── VkResourceFactory               # Buffer/Image/Texture creation + transfer batching
│   ├── VkBufferFactory                 # VMA Buffer strategy
│   ├── VkTextureFactory                # VMA Image + staging upload + attachment views
│   ├── VkTransferBatch                 # merge multiple uploads into a single submit
│   ├── PixelReader                     # GPU → CPU readback (incl. format conversion/flip)
│   ├── VkBuffer                        # VkBuffer + allocation + mappedPointer
│   ├── VkTexture                       # VkImage + view + sampler + sourceImage
│   ├── VkDepthResources                # depth resources
│   ├── VkFrameBufferGpu                # GPU attachment set of a FrameBuffer
│   ├── VkOffscreenTarget               # offscreen color/depth target
│   ├── VkUboLayout                     # UBO fields/offsets/slices
│   ├── VkPushConstantLayout            # per-object push constant layout
│   ├── VkFormats                       # unique Image.Format ↔ VkFormat mapping (§33.3)
│   └── manager/                        # resource managers (interface + implementation)
│       ├── MeshManager                 + VulkanMeshManager
│       ├── TextureManager              + VulkanTextureManager
│       ├── SamplerManager              + VulkanSamplerManager
│       ├── FrameBufferManager          + VulkanFrameBufferManager
│       ├── RenderTargetManager         + VulkanRenderTargetManager
│       ├── MaterialManager             + VulkanMaterialManager
│       ├── BufferObjectManager         + VulkanBufferObjectManager
│       ├── PipelineManager             + VulkanPipelineManager
│       ├── VertexDataConverter         # de-interleave/normalize/Half/Double → float32
│       ├── VertexLayoutResolver        # reflection stageInput → vertex attributes
│       ├── VulkanDeferredReleaseQueue  # deferred release (§25)
│       ├── VkSamplerKey                # sampler dedup key
│       └── VkMaterialKey               # material descriptor key
│
├── descriptor/                         # descriptor pools and layouts
│   ├── VulkanFrameDescriptors          # frame-level pool (auto-grow/keep 16 pools)
│   ├── VulkanMaterialDescriptors       # material-level pool
│   ├── PipelineLayoutFactory           # SetLayout/PipelineLayout cache
│   └── BindingPlanBuilder              # reflection → binding plan
│
├── binding/                            # descriptor binding (flattened)
│   ├── DescriptorSetBinder             # interface
│   ├── DefaultDescriptorSetBinder      # implementation (incl. per-draw fast path)
│   ├── DescriptorBindRequest           # pooled request
│   ├── DescriptorBindResult            # sparse set index + dynamic offset
│   ├── HighFrequencySetProvider        # high-frequency set provider interface
│   ├── HighSetResolveResult            # high-frequency set resolve result
│   ├── FrameSetCache                   # frame-level descriptor cache
│   ├── ObjectHighBindingProvider       # object-level high-frequency provider
│   ├── PlanDrivenSetResolver           # plan-driven writes (per-frame isolated cache)
│   ├── MaterialSetKey                  # material set cache key
│   └── FrameSetKey                     # frame-level set cache key
│
├── cmd/                                # command model
│   ├── DrawCmd / ComputeCmd / CopyCmd  # object pool reuse
│   ├── DrawCmdBuilder                  # state+material+mesh → DrawCmd
│   ├── RendererStateSnapshot           # immutable state snapshot
│   ├── MaterialResolvePlan             # material resolve result/utilities
│   ├── MaterialSnapshotKey             # material snapshot key
│   ├── MaterialBatchKey                # batch sort key
│   ├── TextureFingerprint              # 64-bit texture fingerprint for units 3..15
│   └── AutoInstanceMergeRule           # Layer 3 merge predicate (§37)
│
├── mesh/                               # mesh GPU resources
│   ├── VkMeshGpu                       # VBO/IBO ring slot set
│   └── MeshBufferState                 # pure CPU buffer identity/length comparison
│
├── state/                              # frontend state
│   └── FrontendStateTracker            # jME Renderer state tracking
│
└── util/                               # utilities
    ├── VKUtil                          # general Vulkan utilities (_CHECK_ etc.)
    ├── ShadercUtil                     # raw GLSL → SPIR-V (Shaderc)
    ├── VkBarrierUtil                   # image barriers/layout transitions
    ├── FrameLimiter                    # CPU frame rate limiting (formerly system-level Sync)
    ├── VulkanCacheDirectory            # cache root directory resolution (§34.4)
    └── VulkanPipelineCacheStore        # VkPipelineCache persistence/cleanup

com.jme3.util.vulkan/                   # internal utilities (IOUtils, not part of the public API)
```

### 5.2 Core Class Responsibilities at a Glance

| Class name | Package path | Responsibility |
|------|--------|------|
| `VKRenderer` | `renderer.vulkan` | Implements jME3 `Renderer` and `VkCommandRecorder`; `rebind(runtime)` keeps the Renderer identity across context restarts |
| `VulkanRuntime` | `renderer.vulkan` | Runtime controller coordinating lifecycle, frame loop and resource management |
| `VulkanLauncher` | `renderer.vulkan` | Command-line entry: sets `jme3.renderer=vulkan` + system delegate, then reflectively invokes the application `main` |
| `VulkanBackend` | `renderer.vulkan` | Embedding entry: `createContext` / `createRuntime(settings, sdlWindow)` / `createRenderer` |
| `VulkanSystemDelegate` | `renderer.vulkan` | jME3 system delegate (`extends JmeDesktopSystem`), supports only `Display` contexts; provides `Vulkan.cfg` |
| `VulkanRuntimeOptions` | `renderer.vulkan` | Single read entry for all property/environment-variable switches |
| `VulkanCaps` | `renderer.vulkan` | `VulkanDeviceLimits` → jME `Caps`/`Limits` mapping (unit-testable without a GPU) |
| `VulkanDeviceLimits` | `renderer.vulkan` | Immutable snapshot of physical device limits/features |
| `VkDebugFlags` | `renderer.vulkan` | Debug switches (`SHADER_PRINT_*`, `UBO_DEBUG_*`, `PIPELINE_CACHE_VERIFY`, etc.) |
| **VulkanRuntime component split** | | |
| `VulkanRuntimeState` | `renderer.vulkan.runtime` | Unified state container (manager private fields + interface types + getters/setters; MSAA attachments, taskProfiler, fallback textures) |
| `VulkanRuntimeLifecycle` | `renderer.vulkan.runtime` | Lifecycle management (init/cleanup/recreateSwapchain/resolveMainSamples) |
| `VulkanRuntimeFacade` | `renderer.vulkan.runtime` | Facade proxy layer exposing the resource access API |
| `VulkanRuntimeFrameLoop` | `renderer.vulkan.runtime` | Frame loop driver (renderFrame scheduling) |
| `VulkanRuntimeStats` | `renderer.vulkan.runtime` | Runtime stats counters (pipeline/shader/descriptor/frame phase/discard/merge) |
| `GpuTaskProfiler` | `renderer.vulkan.runtime` | Per-task GPU timestamp query pool (slot × capacity × 2) |
| **Context/window layer** | | |
| `VkContext` | `renderer.vulkan.context` | Vulkan core object wrapper (Instance/Device/Queue/Surface/VMA) |
| `VkDeviceSelector` | `renderer.vulkan.context` | Physical/logical device selector (scoring selection, extension checks and depth format probing split out of VkContext; `jme3.vulkan.device` can override scoring) |
| `VulkanContext` | `renderer.vulkan.window` | `JmeContext` + `WindowHost` implementation: SDL3 window, main loop, SDL input, context restart (reusing the Renderer) |
| `SdlWindow` | `renderer.vulkan.window` | SDL window wrapper (handle/pixel size/surface binding basis) |
| `WindowHost` | `renderer.vulkan.window` | Minimal contract between backend and window host (handle/size/renderable/title/Runtime/Renderer) |
| `LwjglVulkanContext` | `renderer.vulkan.window` | `@Deprecated`, only a compatibility alias of `VulkanContext` |
| **Frame rendering layer** | | |
| `VulkanFrameDriver` | `renderer.vulkan.render` | Frame synchronization control (Semaphore/Fence/Acquire/Submit/Present) |
| `VulkanFrameInfo` | `renderer.vulkan.render` | Frame info wrapper (VkContext/Runtime/Swapchain/size/clearColor) |
| `VulkanCommands` | `renderer.vulkan.render` | Command pool and command buffer lifecycle management |
| `VulkanDescriptors` | `renderer.vulkan.render` | Per-draw UBO management (persistent mapping/slice allocation/writes) |
| `DefaultFrameRecorder` | `renderer.vulkan.render` | Command buffer recording (Barrier/Rendering/Draw/Copy) |
| `DrawExecutor` | `renderer.vulkan.render` | Actual Vulkan command execution for a single DrawCmd |
| `SparseSetBinder` | `renderer.vulkan.render` | Sparse descriptor set binder (split by contiguous set windows) |
| `ViewportScissorState` | `renderer.vulkan.render` | Viewport/scissor rectangle state cache and coordinate conversion |
| `DrawQueue` | `renderer.vulkan.render` | Draw command collection/sorting/dispatch (moved from queue/ to render/) |
| **Swapchain** | | |
| `VulkanSwapchain` | `renderer.vulkan.swapchain` | Swapchain creation/recreation/destruction |
| **Shader layer** | | |
| `VulkanShaders` | `renderer.vulkan.shader` | VkShaderModule management, GLSL→SPIR-V compilation cache, SPIR-V disk hit |
| `ShaderArtifact` | `renderer.vulkan.shader` | Shader artifact wrapper (module/spirv/sourceHash/stage) |
| `VulkanShaderAdapter` | `renderer.vulkan.shader` | Standard jME3 GLSL → Vulkan GLSL adaptation dispatch (up to 5 stages, §30.3) |
| `GlslToSpirv` | `renderer.vulkan.shader` | Shaderc two-pass semantic compilation (OpenGL 4.5 / Vulkan 1.2) |
| `SpirvCrossGlsl` | `renderer.vulkan.shader` | SPIR-V → normalized GLSL 450 without macros or includes |
| `VulkanShaderNormalizer` | `renderer.vulkan.shader` | union UBO, sampler set, location reordering, push constant partitioning, autoInstance SSBO variant |
| `ShaderSourceExtractor` | `renderer.vulkan.shader` | Source extraction/caching, defines injection, POINT_SPRITE guard |
| `UboDataPacker` | `renderer.vulkan.shader` | Generic jME `Uniform` → `float[]` packing (legacy path/A-B comparison) |
| `ShaderAdapterDiskCache` | `renderer.vulkan.shader` | Adaptation result disk cache (`adapter-v5-<sha256>.bin`) |
| `SpirvDiskCache` | `renderer.vulkan.shader` | Final SPIR-V disk cache (`spv-v5-<stage>-<sha256>.spv`) |
| `ShaderStageSet` | `renderer.vulkan.shader` | Shader stage set actually used by the graphics pipeline (VS/TCS/TES/GS/FS, with source and hashes) |
| **Pipeline layer** | | |
| `VulkanPipeline` | `renderer.vulkan.pipeline` | VkPipeline + VkPipelineLayout + descriptor set layout wrapper |
| `VulkanPipelineManager` | `renderer.vulkan.resource.manager` | Global pipeline cache management (incl. compute pipelines + vertex layouts + binding plans) |
| `PipelineLayoutFactory` | `renderer.vulkan.descriptor` | Pipeline layout factory (VkPipelineLayout + VkDescriptorSetLayout creation and caching) |
| `VkPipelineKey` | `renderer.vulkan.pipeline` | Unique identity of the graphics pipeline state |
| `VkComputePipelineKey` | `renderer.vulkan.pipeline` | Unique identity of the compute pipeline state (compHash only) |
| `VkShaderKey` | `renderer.vulkan.pipeline` | Shader combination key (vert/tesc/tese/geom/frag hash + variant) |
| `VkVariantKey` | `renderer.vulkan.pipeline` | Shader variant switches (hasColorMap/hasColor/hasLightMap) |
| `PassKey` | `renderer.vulkan.pipeline` | Render pass format configuration (color/depth format/sample count) |
| `VkVertexInputInfo` | `renderer.vulkan.pipeline` | Vertex input info wrapper |
| **Reflection layer** | | |
| `SpirvReflector` | `renderer.vulkan.reflection` | SPIR-V binary reflection (SPIRV-Cross, merging the results of the 5 graphics stages) |
| `SpirvStageParser` | `renderer.vulkan.reflection` | Single-stage SPIR-V parsing (spvc API) |
| `BindingMerger` | `renderer.vulkan.reflection` | Multi-stage merge strategy for identical (set,binding,type) |
| `VkReflectionManager` | `renderer.vulkan.reflection` | Reflection result cache management |
| `VkReflectionResult` | `renderer.vulkan.reflection` | Reflection result data (bindings/uboMembers/pushConstants/stageInputs) |
| `PipelineDescriptorBindingPlan` | `renderer.vulkan.reflection` | Pipeline-level descriptor binding plan |
| `ParamBindingPlan` | `renderer.vulkan.reflection` | Parameter binding plan (UBO member name→offset mapping) |
| `SetBindingPlan` | `renderer.vulkan.reflection` | Set-level binding plan |
| `BindingPlanEntry` | `renderer.vulkan.reflection` | Descriptor binding entry (binding/type/dynamic/stageFlags/name) |
| **Resource layer (factories)** | | |
| `VkResourceFactory` | `renderer.vulkan.resource` | Vulkan resource factory (Buffer/Image/ImageView/Texture creation) |
| `VkBufferFactory` | `renderer.vulkan.resource` | Dedicated VMA Buffer creator (host/device memory strategy) |
| `VkTextureFactory` | `renderer.vulkan.resource` | Dedicated VMA Image/Texture creator (staging upload flow) |
| `VkTransferBatch` | `renderer.vulkan.resource` | GPU transfer batch processor (merging multiple uploads into a single submit) |
| `PixelReader` | `renderer.vulkan.resource` | GPU → CPU pixel readback (format conversion/vertical flip/face+layer) |
| `VkFormats` | `renderer.vulkan.resource` | Unique `Image.Format` ↔ `VkFormat` mapping (color/depth/compressed, §33.3) |
| `VkPushConstantLayout` | `renderer.vulkan.resource` | Per-object push constant field offsets and total size |
| `VertexDataConverter` | `renderer.vulkan.resource.manager` | Vertex de-interleaving/normalization/Half/Double → tightly packed float32 |
| `VkBuffer` | `renderer.vulkan.resource` | VkBuffer + VMA Allocation wrapper |
| `VkTexture` | `renderer.vulkan.resource` | VkImage + VkImageView + VkSampler wrapper |
| `VkDepthResources` | `renderer.vulkan.resource` | Depth buffer resources |
| `VkFrameBufferGpu` | `renderer.vulkan.resource` | GPU framebuffer resources |
| `VkUboLayout` | `renderer.vulkan.resource` | UBO memory layout blueprint (field offsets/slice sizes) |
| `VkOffscreenTarget` | `renderer.vulkan.resource` | Offscreen render target wrapper |
| **Resource layer (managers — interface-oriented design)** | | |
| `MeshManager` (interface) | `renderer.vulkan.resource.manager` | Mesh resource manager interface |
| `VulkanMeshManager` | `renderer.vulkan.resource.manager` | Mesh GPU resource management; `refresh()` before each draw synchronizes in-place updated/wholly replaced buffers |
| `MeshBufferState` | `renderer.vulkan.mesh` | Pure CPU buffer identity/length comparison (detects terrain LOD index buffer replacement) |
| `TextureManager` (interface) | `renderer.vulkan.resource.manager` | Texture manager interface |
| `VulkanTextureManager` | `renderer.vulkan.resource.manager` | Texture GPU resource management (incl. sRGB linearization control) |
| `SamplerManager` (interface) | `renderer.vulkan.resource.manager` | Sampler manager interface |
| `VulkanSamplerManager` | `renderer.vulkan.resource.manager` | Sampler management (deduplicated by VkSamplerKey) |
| `FrameBufferManager` (interface) | `renderer.vulkan.resource.manager` | Framebuffer manager interface |
| `VulkanFrameBufferManager` | `renderer.vulkan.resource.manager` | Framebuffer management |
| `RenderTargetManager` (interface) | `renderer.vulkan.resource.manager` | Render target manager interface |
| `VulkanRenderTargetManager` | `renderer.vulkan.resource.manager` | Render target management (incl. swapchain/offscreen targets) |
| `MaterialManager` (interface) | `renderer.vulkan.resource.manager` | Material manager interface |
| `VulkanMaterialManager` | `renderer.vulkan.resource.manager` | Material descriptor management (material hash→descriptor set mapping) |
| `BufferObjectManager` (interface) | `renderer.vulkan.resource.manager` | Buffer object manager interface |
| `VulkanBufferObjectManager` | `renderer.vulkan.resource.manager` | SSBO buffer management |
| `PipelineManager` (interface) | `renderer.vulkan.resource.manager` | Pipeline manager interface |
| `VulkanPipelineManager` | `renderer.vulkan.resource.manager` | Global pipeline cache management |
| `VertexLayoutResolver` | `renderer.vulkan.resource.manager` | Vertex input layout resolver |
| `VulkanDeferredReleaseQueue` | `renderer.vulkan.resource.manager` | Deferred release queue |
| `VkSamplerKey` | `renderer.vulkan.resource.manager` | Sampler configuration key |
| `VkMaterialKey` | `renderer.vulkan.resource.manager` | Material configuration key |
| **Descriptor layer** | | |
| `VulkanFrameDescriptors` | `renderer.vulkan.descriptor` | Frame-level descriptor pool (incl. auto-grow strategy) |
| `VulkanMaterialDescriptors` | `renderer.vulkan.descriptor` | Material-level descriptor sets |
| `PipelineLayoutFactory` | `renderer.vulkan.descriptor` | Pipeline layout and descriptor set layout factory |
| `BindingPlanBuilder` | `renderer.vulkan.descriptor` | Descriptor binding plan builder |
| **Binding layer (flattened)** | | |
| `DescriptorSetBinder` (interface) | `renderer.vulkan.binding` | Descriptor set binder interface |
| `DefaultDescriptorSetBinder` | `renderer.vulkan.binding` | Default binder implementation |
| `PlanDrivenSetResolver` | `renderer.vulkan.binding` | Plan-driven set resolver (per-frame isolated cache) |
| `MaterialSetKey` | `renderer.vulkan.binding` | Material descriptor set cache key (extracted from PlanDrivenSetResolver into a top-level class) |
| `FrameSetKey` | `renderer.vulkan.binding` | Frame-level descriptor set cache key (extracted from PlanDrivenSetResolver into a top-level class) |
| `ObjectHighBindingProvider` | `renderer.vulkan.binding` | Object-level high-frequency binding provider |
| `FrameSetCache` | `renderer.vulkan.binding` | Frame-level descriptor cache |
| **Command model** | | |
| `DrawCmd` | `renderer.vulkan.cmd` | Draw command data model (object pool reuse) |
| `DrawCmdBuilder` | `renderer.vulkan.cmd` | Draw command builder |
| `ComputeCmd` | `renderer.vulkan.cmd` | Compute command data model (object pool reuse) |
| `CopyCmd` | `renderer.vulkan.cmd` | Copy command data model (object pool reuse) |
| `RendererStateSnapshot` | `renderer.vulkan.cmd` | Render state snapshot (immutable) |
| `MaterialBatchKey` | `renderer.vulkan.cmd` | Material batch sort key |
| `MaterialResolvePlan` | `renderer.vulkan.cmd` | Material resolve plan |
| `MaterialSnapshotKey` | `renderer.vulkan.cmd` | Material snapshot key |
| `AutoInstanceMergeRule` | `renderer.vulkan.cmd` | Layer 3 auto-instancing merge whitelist: not a pure predicate set (requires `VkMeshGpu` identity); emits the `[stats] instanceMerge:` structural ratio and is also the skeleton of the merge pass. Rule 5 is `VkMeshGpu` **identity** equality (shared Mesh instancing) |
| `TextureFingerprint` | `renderer.vulkan.cmd` | 64-bit fingerprint of texture units 3..15, used as the 4th dimension of the `MaterialEntry` cache key (C7b material cross-contamination regression) |
| **Utility layer** | | |
| `FrameLimiter` | `renderer.vulkan.util` | CPU-side frame rate limiting (adaptive sleep/yield; formerly `system/lwjgl/Sync`) |
| `VulkanCacheDirectory` | `renderer.vulkan.util` | Cache root directory resolution (Windows/macOS/Linux + property overrides) |
| `VulkanPipelineCacheStore` | `renderer.vulkan.util` | Load/verify/persist/cleanup of the `VkPipelineCache` blob (§34.4) |
| `VkBarrierUtil` | `renderer.vulkan.util` | Image barriers, layout transitions, swapchain present transitions |

---

## 6. Core Rendering Pipeline Flow

### 6.1 Full Frame Rendering Sequence

```
[CPU thread]                                        [GPU queue]
    │                                                  │
    ├─ 1. WaitForFence(inFlightFence[frameIndex])       │
    ├─ 2. collectGpuTimestamps(frameIndex)              │
    ├─ 3. onFrameSlotBegin(frameIndex)                  │
    │   ├─ DeferredReleaseQueue.flushForFrame()         │
    │   └─ FrameDescriptors.beginFrame()                │
    ├─ 4. AcquireNextImage(fence=acquireFence) → image  │
    ├─ 5. WaitForFence(acquireFence)                    │
    ├─ 6. WaitForFence(imagesInFlight[imageIndex])      │
    ├─ 7. ResetFence(inFlightFence)                     │
    ├─ 8. beginCommandBuffer(cmd)                       │
    │                                                   │
    │  ┌─ recordFrame(cmd, imageIndex, frameIndex)      │
    │  │                                                │
    │  ├─ precomputeAndSort → RenderPass[]              │
    │  ├─ [Compute] execute compute commands (before all passes) │
    │  ├─ for each pass:                                │
    │  │   ├─ beginPass: layout transition → BeginRendering │
    │  │   ├─ opaque draw (after sorting)               │ ──→ GPU starts executing
    │  │   ├─ transparent draw (submission order)       │
    │  │   └─ EndRendering → MSAA resolve (if needed)   │
    │  ├─ Copy command execution                        │
    │  └─ Barrier: SwapchainImage → PRESENT_SRC         │
    │                                                   │
    ├─ 9. endCommandBuffer(cmd)                         │
    ├─10. QueueSubmit(cmd, fence, renderFinishedSem)    │ ──→ GPU executes commands
    ├─11. QueuePresent(imageIndex)                      │ ──→ display to screen
    └─12. frameIndex = (frameIndex+1) % 2               │
```

### 6.2 jME3 Engine Call Chain

```
SimpleApplication.start()
  └─ JmeSystem / VulkanSystemDelegate.newContext()
      └─ VulkanContext created
          ├─ configureSdlVulkanLoader() (macOS bridges MoltenVK, §28.3)
          ├─ SDL_InitSubSystem(VIDEO | EVENTS)
          ├─ SDL_CreateWindow(VULKAN flag) + position/fullscreen/DPI
          ├─ SdlKeyInput / SdlMouseInput / SdlJoystickInput (from jme3-lwjgl3)
          ├─ VulkanRuntime runtime = new VulkanRuntime(settings)
          ├─ VKRenderer renderer = new VKRenderer(runtime, DrawCmdBuilder, DefaultDescriptorSetBinder)
          │     or renderer.rebind(runtime) (context restart, keeping the Renderer identity)
          ├─ runtime.init(windowHandle)
          │   └─ VkContext.init() → Instance/Surface/Device/Queue/VMA/PipelineCache
          └─ renderer.initialize() (Caps/Limits, DrawExecutor, FrameRecorder)

Main loop (VulkanContext.runLoop()):
  ├─ pollSdlEvents(true)              ← handle exit/resize events first
  ├─ listener.update()                ← jME3 scene update
  ├─ runtime.renderFrame()            ← Vulkan rendering
  │   └─ frameLoop.renderFrame()
  │       └─ frameDriver.renderOneFrame()
  │           └─ recorder.recordFrame()
  │               └─ drawExecutor.executeList() (by RenderPass)
  ├─ renderer.postFrame()             ← post-frame cleanup
  ├─ FrameLimiter.sync(targetFramerate) ← framerate limiting
  └─ pollSdlEvents(true)              ← poll once more to reduce input latency
```

### 6.3 VKRenderer Detailed Implementation

`VKRenderer` implements both jME3's `Renderer` interface and the internal `VkCommandRecorder` interface, and is the core bridge between the engine and the Vulkan backend. **It uses constructor injection**: subsystem dependencies are created and injected by the outside (`VulkanContext` / `VulkanBackend`).

```
VKRenderer
  ├─ implements the Renderer interface (called by the jME3 engine)
  │   ├─ renderMesh()         → skip empty mesh → meshManager.refresh() → build DrawCmd → enqueue
  │   ├─ setShader()          → FrontendStateTracker.setShader()
  │   ├─ setTexture()         → FrontendStateTracker.setTexture()
  │   ├─ setFrameBuffer()     → FrontendStateTracker.setFrameBuffer()
  │   ├─ clearBuffers()       → FrontendStateTracker.setClearBuffers()
  │   ├─ setViewPort()        → FrontendStateTracker.setViewport()
  │   ├─ deleteShader()       → defensive unbind + deferred GPU resource cleanup
  │   ├─ deleteFrameBuffer()  → defensive unbind + deferred GPU resource cleanup
  │   ├─ dispatchCompute()    → build ComputeCmd → enqueue
  │   ├─ copyFrameBuffer()    → build CopyCmd → enqueue (color/depth selectable separately)
  │   ├─ readFrameBufferWithFormat() → flushOffscreenDraws() first, then readback (§21.5)
  │   └─ startProfiling/stopProfiling/getProfilingTime → DrawQueue taskId + GpuTaskProfiler
  │
  ├─ implements the VkCommandRecorder interface (called by the frame loop)
  │   ├─ recordFrame()        → delegates to DefaultFrameRecorder
  │   ├─ hasOffscreenOnlyWork() / recordOffscreenPasses() / onOffscreenWorkFlushed()
  │   └─ (offscreen synchronous readback path, §21.5)
  │
  ├─ rebind(runtime)          → rebind the new runtime on context restart and rebuild Caps/Limits
  └─ constructor-injected components
      ├─ FrontendStateTracker  ← created internally, frontend state tracking
      ├─ DrawQueue             ← created internally, draw command queue
      ├─ DrawCmdBuilder        ← injected externally (created by VulkanContext / VulkanBackend)
      ├─ DefaultDescriptorSetBinder ← injected externally (FrameSetCache + ObjectHighBindingProvider)
      ├─ DrawExecutor          ← assembled automatically from the binder
      └─ DefaultFrameRecorder  ← assembled automatically from stateTracker + drawQueue + drawExecutor
```

**Key design**:
- All `Renderer` interface methods only modify `FrontendStateTracker` state or enqueue commands, and **never issue Vulkan calls directly**
- `renderMesh()` first discards empty meshes with `vertexCount == 0` (atlas pages unused by BitmapText), then calls
  `meshManager.refresh(mesh)` to synchronously update in place / replace the whole buffer, and finally builds an immutable `DrawCmd`
- Many OpenGL-specific methods (such as `glEnable`/`glDisable`) stay as empty implementations with explanatory comments
- The `discardPendingDraws()` method is used to drop all pending draw commands when the framebuffer size is zero
- On context restart the **same `VKRenderer` is reused**: jME's `RenderManager` and the font upload callbacks hold
  on to the Renderer captured the first time, so swapping in a new object would make them keep calling the already cleaned-up old runtime (`VulkanContextRestartTest`)

### 6.4 DrawCmdBuilder Build Flow

`DrawCmdBuilder` is responsible for converting jME3 render state + Mesh + Material into a `DrawCmd`. **The shader source utilities live in the `shader/` package** (`ShaderSourceExtractor`, `UboDataPacker`), **the material resolution logic is extracted into `MaterialResolvePlan`**, and `BuildShader` (`ShaderStageSet`) is cached along with the command on the hit path:

```
build(mesh, lod, count, instanceData, snapshot[, meshGpu]) → DrawCmd
  │
  ├─ 1. Extract five-stage shader sources (ShaderSourceExtractor)
  │   ├─ get vert/tesc/tese/geom/frag sources from the Shader object
  │   ├─ cache into shaderCache (WeakHashMap<Shader, CachedShaderData>)
  │   └─ inject the #define block after the #version line (variant macros + VULKAN_INSTANCE_SSBO marker)
  │
  ├─ 2. Compute the source hash + assemble ShaderStageSet
  │
  ├─ 3. Resolve textures and colors (MaterialResolvePlan)
  │   ├─ tex0 (UNIT_TEX0=0)    → main color map
  │   ├─ light (UNIT_LIGHT=1)  → light map/shadow map
  │   ├─ extra (UNIT_EXTRA=2)  → extra texture
  │   ├─ color snapshot (resolveColorSnapshot)
  │   └─ custom texture slots (customImageSlots/customImageTextures, 32 slots)
  │
  ├─ 4. Resolve/reuse static pipeline state (StaticVariant, §6.5)
  │   └─ VkPipelineKey / VulkanPipeline / VkUboLayout / VkPushConstantLayout
  │      / PipelineDescriptorBindingPlan
  │
  ├─ 5. Build MaterialEntry and MaterialBatchKey (the key contains the four-dimensional fingerprint of §6.5)
  │
  ├─ 6. Warm up the pipeline (compilation + reflection are only triggered on a StaticVariant miss)
  │
  ├─ 7. Pack UBO / push constant
  │   ├─ fast path: UboPackPlan (field → Uniform reference / offset / write strategy)
  │   └─ legacy path: UboDataPacker.writeValToFloatArray() (used by A-B)
  │
  └─ 8. Acquire a DrawCmd from the object pool and fill it (including bindingPlan / shaderStages / profileTaskId)
```

**UboDataPacker** is responsible for converting the various Uniform parameter types in a jME3 Shader into float[]:
- Float scalar: `Float → float[1]`
- Vector: `Vector2f/3f/4f → float[2/3/4]`
- Color: `ColorRGBA → float[4]`
- Matrix: `Matrix3f → float[9]`, `Matrix4f → float[16]`
- Buffer types: `FloatBuffer → float[]`, `IntBuffer → converted to float[]`
- Look up the UBO offset corresponding to the parameter name via `ParamBindingPlan` and write there

**ShaderSourceExtractor** is responsible for extracting, caching and preprocessing GLSL sources from a jME3 `Shader` object:
- Extract the GLSL source of each stage from the Shader's ShaderSource list
- Cache by `(Shader, stage)` to avoid repeated extraction
- Inject variant macros (`#define HAS_COLORMAP` etc.) after the `#version` line

**UBO Parameter Name Normalization**:
```
PARAM_NAME_CACHE (ConcurrentHashMap)
  ├─ Normalize names such as "m_Color" / "G_WorldViewProjectionMatrix"
  └─ Used for O(1) lookup of the binding slot in ParamBindingPlan
```

### 6.5 Material / Static Pipeline State Caching

The two most expensive steps in `DrawCmdBuilder.build()` are: resolving the material snapshot (`MaterialSnapshotKey` /
`MaterialResolvePlan` / `VkVariantKey` / sampler slots) and building the `VkPipelineKey`
(converting the whole `RenderState`, cloning two `int[]`, hashing all pipeline state, followed by 5
pipeline-related HashMap lookups).

The early implementation used a single "previous draw" cache to skip them, with a hit condition that included `mesh == cachedMesh`
(object identity). In a jME scene every `Geometry` has its own `Mesh` instance, so this cache in fact
**never hit**: with the RTS empty scene at 800 draws/frame, JFR sampling put 39% in `DrawCmdBuilder.build`,
while the OpenGL backend's renderer itself accounted for only 7%.

It is now split into two layers, and all keys are **values/combinations** rather than "the previous draw":

| Layer | Key | Cached content |
|---|---|---|
| Material entry `MaterialEntry` | `(Shader identity, tex0, light, extra, unit3..15 fingerprint)` | Shader product `CachedShaderData`, material snapshot, resolve plan, variant, three samplers, custom texture slots, `MaterialBatchKey` |
| Pipeline variant `StaticVariant` | `(renderState value signature, frameBuffer, mesh layout signature, alphaToCoverage)` | `VkPipelineKey` / `VulkanPipeline` / `VkUboLayout` / `VkPushConstantLayout` / `PipelineDescriptorBindingPlan` |

Key points:

- **A Shader is only a candidate set, not a material identity**. In the RTS measurement, 204 `Material`s corresponded to only 10
  `Shader`s, so `MaterialEntry` hangs off `IdentityHashMap<Shader, MaterialEntryList>`
  and is then found linearly by texture combination (usually 1~3 groups per shader).
- **The key must be as wide as the cached data**: the sampler slots resolved on the first draw cover all units of the binding plan
  (up to 16), while jME 3.10's `TechniqueDef` shares `Shader` instances by defines — comparing only
  tex0/light/extra (units 0/1/2) would let materials that differ only in unit≥3 cross-wire textures, and live materials that swap
  unit≥3 textures would not take effect (confirmed by the C4b probe, 2026-11-29). Fix: `TextureFingerprint.fingerprint()`
  does an identity-hash of units 3..15 of the snapshot mixed with a positional salt, as the 4th dimension of the key; the fingerprint is
  computed in `FrontendStateTracker.createSnapshot` together with the texture array copy (the fast path for unchanged state
  reuses the previous result directly). Unit test: `TextureFingerprintTest`.
- `renderState` uses the 64-bit value signature of `renderStateSignature(rs)`, because each `Material`
  may hold its own `RenderState` instance (the field set matches `VkPipelineKey.fromHashes`).
- `mesh` uses `meshLayoutSignature(mesh)`: **primitive topology + vertex attribute set + component count**.
- Only on a miss does it go through `buildPipelineKey()`, using the reused `scratchComponentCounts` /
  `scratchLocations` scratch arrays, so no more `int[16]×2` allocation per draw (the `VkPipelineKey` constructor
  clones internally, so the scratch arrays can be safely reused).
- Instanced draws (`instanceData != null`) do not participate in the pipeline variant cache: `boundMask` is also affected by the instance
  buffer.
- `MaterialEntry` and the whole `VulkanPipeline`/UBO layout stay resident per material and are removed on `deleteShader()`.

**Measurement (RTS autostart, 800 draws/frame, RTX 3070 Ti, 1920×1080)**:

| Metric | Before fix | After fix |
|---|---|---|
| fps | 402 | 560~640 |
| Frame time | 2.45 ms | 1.55~1.78 ms |
| `pipelineResolve` hit rate | — | **100.00%** (miss only 39 cold starts) |

**Correctness fallback**: `-Djme3.vulkan.debug.pipelineCacheVerify=true`
(`VkDebugFlags.PIPELINE_CACHE_VERIFY`) rebuilds the full key on every hit and asserts equality.
`gpuSmoke` used it to run all 45 demos (deferred rendering / terrain / shadows / post-processing / MRT / cube RT).

**Observability**: `VulkanRuntimeStats.pipelineResolveHit/Miss` accumulates hit and miss counts;
`-Djme3.vulkan.stats=true` prints
`[stats] pipelineResolve: hit=… miss=… hitRate=…%` on exit. A hit rate near 100% shows that
"merging the 5 pipeline lookups" is no longer worth doing.

**Diagnosing draw composition**: `-Djme3.vulkan.debug.profiling=true` additionally prints
`[profiling] passes=… meshes=[Mesh=…, Quad=…, Sphere=…]` every frame, counting draws by mesh implementation class
(the RTS startup scene is `Mesh≈790`, i.e. j3ui/text geometry, `Quad≈23`, `Sphere≈3`).

### 6.6 DrawCmd Object Pool
`DrawCmd`, `ComputeCmd` and `CopyCmd` all use the object pool pattern to avoid heavy per-frame GC:

```
DrawCmd object pool
  ├─ POOL = new DrawCmd[65536]
  ├─ acquire() → get from the pool or create a new instance
  ├─ recycle() → reset fields and return to the pool
  └─ isRenderable() → pipelineKey + mesh + shaderStages(VS+FS) are all valid

Other command pools
  ├─ ComputeCmd.POOL = 256
  └─ CopyCmd.POOL     = 64

DrawQueue capacity limits
  ├─ MAX_QUEUED_DRAWS  = 200,000 (draws + computes combined)
  ├─ MAX_QUEUED_COPIES = 64
  └─ On overflow, only drop and accumulate [stats] dropped: (control flow is unchanged)
```

---

## 7. Vulkan Context and Device Initialization

### 7.1 VkContext Initialization Flow

`VkContext` encapsulates the creation and destruction of the core Vulkan objects. Its constructor takes a `debug` parameter that controls whether debugging features are enabled. **The device selection logic has been split out into `VkDeviceSelector`**, which handles physical device scoring, extension checks, queue family lookup and depth format probing.

Device selection scores by "discrete GPU > integrated GPU > other" by default (it does not read the Windows per-application GPU preference); setting `-Djme3.vulkan.device=<index|name substring>` (or the environment variable `JME3_VULKAN_DEVICE`) explicitly designates a physical device, and a match still requires a graphics+present queue family; if nothing matches, a warning is logged and it falls back to scoring. The selected result is exposed through `VulkanRuntime.getDeviceName()` / `getDeviceLimits()`, so applications can echo the GPU actually in use.

```
VkContext.init(SdlWindow)
  │
  ├─ 1. Get the SDL Vulkan instance extensions
  │     └─ SDL_Vulkan_GetInstanceExtensions()
  │
  ├─ 2. Check validation layer availability
  │     └─ VK_LAYER_KHRONOS_validation
  │
  ├─ 3. Check the debug extension
  │     └─ VK_EXT_DEBUG_UTILS_EXTENSION_NAME
  │
  ├─ 4. Create the VkInstance
  │     ├─ API version: VK_API_VERSION_1_2
  │     ├─ Application name: "JME_Vulkan"
  │     └─ Engine name: "jMonkeyEngine"
  │
  ├─ 5. Create the Debug Messenger (optional)
  │     └─ Listen for ERROR + WARNING levels
  │
  ├─ 6. Create the VkSurface (via SDL_Vulkan_CreateSurface)
  │
  ├─ 7. Enumerate physical devices
  │     └─ vkEnumeratePhysicalDevices()
  │
  ├─ 8. Check device extensions
  │     ├─ VK_KHR_swapchain (required)
  │     └─ VK_KHR_dynamic_rendering (required)
  │
  ├─ 9. Query device properties and limits
  │     ├─ Copy into VulkanDeviceLimits (then release the local structs)
  │     └─ minUniformBufferOffsetAlignment / maxSamplerAnisotropy /
  │        maxPushConstantsSize / sampleCounts / maxPerStageDescriptor*
  │
  ├─ 10. Query and enable device features
  │      ├─ samplerAnisotropy (enable if supported)
  │      ├─ fillModeNonSolid (wireframe) / wideLines (line width > 1)
  │      ├─ tessellationShader / geometryShader (enable if supported, §33.2.1)
  │      └─ dynamicRendering
  │
  ├─ 11. Select the queue family
  │      └─ Must find a unified graphics+present queue family; error if only graphics without present
  │
  ├─ 12. Create the logical device
  │      ├─ Enable the above features + DynamicRendering
  │      └─ Enable the swapchain + dynamic_rendering extensions
  │
  ├─ 13. Get the device queue
  │
  ├─ 14. Verify the DynamicRendering function pointers
  │      ├─ vkCmdBeginRenderingKHR / vkCmdBeginRendering
  │      └─ vkCmdEndRenderingKHR / vkCmdEndRendering
  │
  ├─ 15. Query surface capabilities and the present mode set (the four elements are printed in the startup log)
  │
  ├─ 16. Probe surface formats
  │      ├─ UNORM: B8G8R8A8_UNORM or R8G8B8A8_UNORM
  │      └─ SRGB:  B8G8R8A8_SRGB or R8G8B8A8_SRGB
  │
  ├─ 17. Select the depth format
  │      └─ VkDeviceSelector.selectDepthFormat() (prefers D24S8 / D32)
  │
  ├─ 18. Create the VkPipelineCache
  │      └─ VulkanPipelineCacheStore.open(vendorId, deviceId, pipelineCacheUUID) (§34.4)
  │
  ├─ 19. Create the timestamp query pool (whole-frame time, §31.5)
  │
  └─ 20. Create the VMA Allocator
         └─ vmaCreateAllocator() (vulkanApiVersion = VK_API_VERSION_1_2)
```

### 7.2 VkContext Core Fields

| Field | Type | Description |
|------|------|------|
| `instance` | `VkInstance` | Vulkan instance |
| `physicalDevice` | `VkPhysicalDevice` | Physical GPU device |
| `device` | `VkDevice` | Logical device |
| `queue` | `VkQueue` | Graphics+present queue |
| `surface` | `long` | Window surface |
| `vmaAllocator` | `long` | VMA memory allocator handle |
| `queueFamilyIndex` | `int` | Index of the selected queue family |
| `colorFormatUnorm` / `colorSpaceUnorm` | `int` | UNORM color format and colorspace (paired) |
| `colorFormatSrgb` / `colorSpaceSrgb` | `int` | sRGB color format and colorspace (paired) |
| `depthFormat` | `int` | Depth buffer format (probed from the device, commonly D24S8 / D32_SFLOAT) |
| `deviceLimits` | `VulkanDeviceLimits` | Immutable device capability snapshot (§33.1) |
| `pipelineCache` | `long` | `VkPipelineCache` (including the blob loaded from disk) |
| `surfaceCaps` | `VkSurfaceCapabilitiesKHR` | Surface capabilities (extent/transform/usage) |
| `supportedPresentModes` | `int[]` | The full set of driver-supported present modes |
| `samplerAnisotropyEnabled` / `fillModeNonSolidEnabled` / `wideLinesEnabled` | `boolean` | Optional features that have been enabled |
| `tessellationShaderEnabled` / `geometryShaderEnabled` | `boolean` | Used for `Caps.TesselationShader` / `Caps.GeometryShader` |

---

## 8. Swapchain Management

### 8.1 The VulkanSwapchain Class

`VulkanSwapchain` (`swapchain/VulkanSwapchain.java`) manages the complete swapchain lifecycle,
including creation, parameter configuration, image layout tracking, recreation and destruction. Internally it maintains the current layout state of every swapchain image and of the depth buffer,
and supports UNORM/SRGB dual-format modes as well as FIFO/IMMEDIATE/MAILBOX present mode selection (C5).

### 8.2 Creation Parameters (C5: all checked against `VkSurfaceCapabilitiesKHR`)

surface caps are queried once in `VkContext.init()` and recorded in the startup log
(`minImageCount / maxImageCount / currentTransform / supportedUsageFlags / presentModes`);
the resize path separately queries the extent bounds on demand with `querySurfaceExtentBounds()` (see §8.3).

| Parameter | Value | Description |
|------|-----|------|
| `minImageCount` | ≥ driver `minImageCount` (can be overridden with `-Djme3.vulkan.swapchainImages=N`, with lower-bound clamping to prevent VUID-presentMode-02839; further clamped to ≥2 for IMMEDIATE/MAILBOX) | min+1 was rejected by a same-day A/B: present 2.811→2.767 ms (-1.6% < 20%), windowed present cost is not image starvation |
| `imageFormat` / `imageColorSpace` | dynamically selected, matched in pairs | The UNORM/SRGB format and its respective colorspace come from the same surface format entry |
| `imageUsage` | requested value ∩ `supportedUsageFlags` | An explicit WARNING when TRANSFER_SRC/DST is dropped (copy/readback to the main target would stop working) |
| `preTransform` | `currentTransform` | Non-IDENTITY (rotated screen) is flagged in the startup log; imageExtent/viewport adaptation is left for later |
| `compositeAlpha` | OPAQUE, falling back to the lowest bit of `supportedCompositeAlpha` + WARNING when missing | VUID-compositeAlpha-01280: must be a bit within the supported set (Android surfaces may support only INHERIT) |
| `presentMode` | `-Djme3.vulkan.present=fifo\|mailbox\|immediate` override > vsync→FIFO > IMMEDIATE→MAILBOX→FIFO | The fallback chain guarantees creation does not fail because a driver lacks a mode; the actually selected value is recorded in stats (printed on the bench env-anchor line) |
| `clipped` | VK_TRUE | Allows the driver to clip content outside the window |

### 8.3 Swapchain Recreation (including WSI extent race protection)

Recreation is triggered when the window size changes or `VK_ERROR_OUT_OF_DATE_KHR` is received:

```
VulkanRuntime.requestResize(w, h)
  └─ reshapeRequested.set(true)
      └─ FrameLoop detects the flag → lifecycle.recreateSwapchain()
          ├─ extent bounds check (C5): fbW×fbH triggers an on-demand query of the surface min/maxImageExtent;
          │   out of bounds ⇒ reshapeRequested is set again and postponed to the next frame — after a window resize, SDL
          │   updates its size before the driver's currentExtent, so recreating immediately would violate
          │   VUID-VkSwapchainCreateInfoKHR-pNext-07781 (confirmed by VulkanContextResizeTest)
          └─ swapchain.recreate(w, h, srgb)
              ├─ destroy the old ImageView / Depth / Swapchain
              ├─ create the new Swapchain (§8.2 parameters)
              ├─ acquire the new Images + ImageViews
              └─ create the new Depth resource
```

### 8.4 Layout Tracking

The swapchain maintains the current layout state of every image and of the depth buffer:
- `imageLayouts[]`: the current VkImageLayout of each swapchain image
- `depthLayout`: the current VkImageLayout of the depth buffer
- Both initially `VK_IMAGE_LAYOUT_UNDEFINED`

---

## 9. Frame Loop and Synchronization Mechanism

The frame loop is the core scheduling system of the whole Vulkan backend, spanning four layers: `VulkanContext` → `VulkanRuntime` → `VulkanRuntimeFrameLoop` → `VulkanFrameDriver`. Its design goal is to achieve CPU/GPU pipeline parallelism while guaranteeing safe cooperation among three parties: the **CPU thread** (recording commands), the **GPU graphics queue** (executing rendering) and the **presentation engine** (displaying to the screen).

### 9.1 Architecture Layer Overview

Rendering each frame is a layer-by-layer delegation process, from the SDL3 window event loop down to the Vulkan submission:

```
VulkanContext.runLoop()           ← driven by the SDL3 event loop (fires every frame)
  │
  ├─ listener.update()                 ← jME3 engine scene update (application logic)
  ├─ runtime.renderFrame(tpf, ...)     ← runtime entry point
  │   └─ frameLoop.renderFrame()       ← VulkanRuntimeFrameLoop
  │       ├─ check reshapeRequested    ← trigger swapchain recreation
  │       ├─ update time/angle         ← animation driver
  │       ├─ build VulkanFrameInfo     ← frame context data packet
  │       └─ frameDriver.renderOneFrame() ← VulkanFrameDriver (core synchronization)
  │           ├─ wait for the frame slot Fence  ← CPU/GPU synchronization
  │           ├─ acquire the swapchain image    ← vkAcquireNextImageKHR
  │           ├─ record the command buffer      ← recorder.recordFrame()
  │           ├─ submit to the GPU queue        ← vkQueueSubmit
  │           └─ present to the screen          ← vkQueuePresentKHR
  ├─ renderer.postFrame()              ← post-frame cleanup (DrawCmdBuilder.endDebugFrame)
  └─ FrameLimiter.sync(targetFramerate)        ← CPU-side framerate limiting
```

### 9.2 Main Loop Entry (`VulkanContext.runLoop()`)

**File**: `window/VulkanContext.java` (`runLoop`)

The main loop runs in the SDL3 window context and executes the following phases every frame:

| Phase | Method | Responsibility |
|------|------|------|
| 0. Restart check | `needRestart` | Defer `restartContext()` to a frame boundary (§34.1) |
| 1. Event polling | `pollSdlEvents(true)` | Handle exit/resize first, so a frame is not recorded just before a recreation |
| 2. Scene update | `listener.update()` | jME3 engine updates the scene graph, animation, physics, etc. frame by frame |
| 3. Vulkan rendering | `runtime.renderFrame()` | Build and submit all rendering commands (see §9.3-§9.4) |
| 4. Post-frame processing | `renderer.postFrame()` | Frame-level cleanup (debug output, stats finalization) |
| 5. Framerate limiting | `FrameLimiter.sync(targetFramerate)` | CPU-side adaptive sleep/yield algorithm (see §9.8) |
| 6. Event polling | `pollSdlEvents(true)` | Drain events once more at the end of the frame |

Window resize events notify the frame loop asynchronously through the `reshapeRequested` flag. When `frameRate <= 0` and
`!autoFlush`, the rate is limited to 20 FPS (consistent with jME `LwjglWindow` behavior).

### 9.3 Runtime Frame Scheduling (`VulkanRuntimeFrameLoop.renderFrame()`)

**File**: `runtime/VulkanRuntimeFrameLoop.java` (`renderFrame`)

This layer handles frame-level coordination, sitting between `VulkanRuntime` and `VulkanFrameDriver`:

```
renderFrame(tpf, recorder, clearColor)
  │
  ├─ 1. Null checks → skip when s.vk is null, cleaningUp is true, or recorder is null
  │
  ├─ 2. reshapeRequested check
  │     └─ AtomicBoolean.getAndSet(false) → atomically fetch and clear
  │     └─ if true → lifecycle.recreateSwapchain()
  │          └─ recreate swapchain + depth buffer + command buffers (see §9.7)
  │
  ├─ 3. Update animation time
  │     ├─ now = System.nanoTime()
  │     ├─ s.angle += (now - s.lastTimeNs) / 1E9f
  │     └─ s.lastTimeNs = now
  │
  ├─ 4. Framebuffer size check
  │     └─ fbW ≤ 0 || fbH ≤ 0 → discardPendingDraws() drops all draw commands, skip rendering
  │
  ├─ 5. Build VulkanFrameInfo (frame context data packet, size taken from window.fbWidth()/fbHeight())
  │
  └─ 6. FrameResult = frameDriver.renderOneFrame(commands, recorder, frameInfo)
        └─ NEEDS_SWAPCHAIN_RECREATE → set reshapeRequested
```

**Design points**:
- `reshapeRequested` uses `AtomicBoolean`, supporting asynchronous setting from the SDL event thread
- The `cleaningUp` atomic flag prevents frame rendering from continuing during shutdown
- Zero-sized framebuffers (e.g. minimized windows) are safely discarded via `discardPendingDraws()`, without triggering any Vulkan calls

### 9.4 Core Frame Driver and Synchronization Mechanism (`VulkanFrameDriver`)

**File**: `render/VulkanFrameDriver.java`

This is the core of the frame loop. It manages all Vulkan synchronization primitives and the complete Acquire → Record → Submit → Present lifecycle.

#### 9.4.1 Synchronization Resources

`VulkanFrameDriver` maintains two groups of resources allocated per frame, plus two groups allocated per swapchain image:

| Resource | Count | Purpose | Signaler | Waiter |
|------|------|------|--------|--------|
| `acquireFence[]` | 2 | Swapchain image acquisition complete | Presentation engine (the fence parameter of `vkAcquireNextImageKHR`) | CPU (waits immediately after acquire) |
| `inFlightFence[]` | 2 | Submitted command execution complete | GPU queue (signaled on Submit) | CPU (waits at the start of the same slot next frame) |
| `renderFinishedSem[]` | N (= number of swapchain images) | Rendering complete | GPU queue (signaled on Submit) | Presentation engine (waits on Present) |
| `imagesInFlight[]` | N | The frame fence of the most recent use of that image | - | CPU (checked after Acquire) |

**Initialization** (`VulkanFrameDriver.init()`): `inFlightFence` is created with `VK_FENCE_CREATE_SIGNALED_BIT`
so that the first frame needs no wait; `acquireFence` has no signal bit. `renderFinishedSem` and
`imagesInFlight` are recreated by `ensureSwapchainResources(imageCount)` when the number of swapchain images changes.

> Difference from the old implementation (important): **acquire no longer uses a binary semaphore**. `vkAcquireNextImageKHR`
> only signals `acquireFence`, and the CPU immediately waits with `vkWaitForFences` until the image is really available; therefore
> `vkQueueSubmit` has `waitSemaphoreCount = 0`. `renderFinishedSem` also changed to
> **one per swapchain image** (instead of one per frame), avoiding semaphore reuse when the image count > FIF.

#### 9.4.2 Complete Frame Stepping Flow

`renderOneFrame(commands, recorder, frameInfo)` executes 10 steps in the following strict order:

```
Frame start
  │
  ├── Step 1: CPU waits for the frame slot
  │   └─ vkWaitForFences(inFlightFence[frameIndex], timeout=Long.MAX_VALUE)
  │      └─ The previous frame's GPU submission in this slot has fully completed
  │      └─ Then runtime.collectGpuTimestamps(frameIndex) (that slot's queries are now readable)
  │
  ├── Step 2: Frame slot begin
  │   ├─ runtime.setCurrentFrameSlot(frameIndex)
  │   └─ runtime.onFrameSlotBegin(frameIndex)
  │       ├─ deferredReleaseQueue.flushForFrame(frameIndex)  ← deferred reclaim (§9.9)
  │       └─ frameDesc[frameIndex].beginFrame()              ← vkResetDescriptorPool
  │
  ├── Step 3: Acquire the swapchain image (host synchronization)
  │   └─ result = vkAcquireNextImageKHR(swapchain, Long.MAX_VALUE,
  │             signalSemaphore=VK_NULL_HANDLE, fence=acquireFence[frameIndex])
  │      ├─ VK_ERROR_OUT_OF_DATE_KHR → return NEEDS_SWAPCHAIN_RECREATE
  │      └─ VK_SUCCESS / VK_SUBOPTIMAL_KHR → continue
  │   └─ vkWaitForFences(acquireFence[frameIndex]) + vkResetFences(...)
  │      └─ The subsequent Submit no longer needs to wait for any acquire semaphore
  │
  ├── Step 4: In-flight image protection
  │   └─ ensureSwapchainResources(imageCount)
  │   └─ if imagesInFlight[imageIndex] != VK_NULL_HANDLE:
  │       └─ vkWaitForFences(imagesInFlight[imageIndex], Long.MAX_VALUE)
  │   └─ imagesInFlight[imageIndex] = currentFence
  │
  ├── Step 5: Reset the Fence
  │   └─ vkResetFences(currentFence)  → restore from signaled to unsignaled
  │
  ├── Step 6: Record the command buffer
  │   ├─ cmd = commands.beginRecording(imageIndex)
  │   │   ├─ vkResetCommandBuffer(cmd, 0)
  │   │   └─ vkBeginCommandBuffer(cmd, ...)
  │   ├─ recorder.recordFrame(cmd, imageIndex, frameIndex, frameInfo)
  │   └─ commands.endRecording(imageIndex)
  │
  ├── Step 7: Submit to the GPU queue
  │   └─ vkQueueSubmit(queue, VkSubmitInfo):
  │       ├─ waitSemaphoreCount: 0
  │       ├─ cmdBuffers:        [cmdBuffer]
  │       ├─ signalSemaphore:   renderFinishedSem[imageIndex]
  │       └─ fence:             inFlightFence[frameIndex]
  │   └─ runtime.markGpuTimestampsSubmitted(frameIndex)
  │
  ├── Step 8: Present to the screen
  │   └─ result = vkQueuePresentKHR(queue, VkPresentInfoKHR):
  │       ├─ waitSemaphore: renderFinishedSem[imageIndex]
  │       ├─ swapchains:    [swapchain]
  │       └─ imageIndices:  [imageIndex]
  │       ├─ VK_SUCCESS → normal present
  │       ├─ VK_SUBOPTIMAL_KHR → flag that recreation is needed
  │       └─ VK_ERROR_OUT_OF_DATE_KHR → flag that recreation is needed
  │
  ├── Step 9: Frame slot rotation + phase timing
  │   ├─ stats.onFrameStages(wait, acquire, record, submit, present, total)
  │   └─ frameIndex = (frameIndex + 1) % MAX_FRAMES_IN_FLIGHT
  │
  └── Step 10: Return status
      └─ Acquire/Present is OUT_OF_DATE or SUBOPTIMAL → NEEDS_SWAPCHAIN_RECREATE, otherwise OK
```

### 9.5 Synchronization Primitives in Detail

#### 9.5.1 Fence — Synchronization Between CPU and GPU

A Fence is a GPU signal that the CPU can wait on. The frame loop uses three kinds of Fence:

**`inFlightFence[2]`** — frame slot Fence:
- **Purpose**: limit how many frames the CPU can run ahead of the GPU (at most 1 frame ahead with FIF=2)
- **Signaler**: the GPU when `vkQueueSubmit` completes
- **Waiter**: the CPU the next time the same slot is used (step 1)
- **Design rationale**: with FIF=2, `frameIndex` alternates between 0 and 1. After `frameIndex=0` is submitted in frame N, frame N+1 uses slot 1 and frame N+2 returns to slot 0. At that point `inFlightFence[0]` is either already completed by the GPU and in the signaled state (the normal case), or the CPU blocks waiting (the GPU is behind == the pipeline depth limit is reached)

**`acquireFence[2]`** — image acquisition Fence:
- **Purpose**: let the CPU wait for `vkAcquireNextImageKHR` to complete with synchronous semantics
- **Signaler**: the presentation engine (the fence parameter of `vkAcquireNextImageKHR`)
- **Waiter**: the CPU calls `vkWaitForFences` **immediately** after acquire returns
- **Result**: Submit no longer needs to wait for an acquire semaphore, `waitSemaphoreCount = 0`; the cost is one extra fence wait on the CPU side (measurable via `[stats] frame ... acquire=`)

**`imagesInFlight[]`** — swapchain image Fence:
- **Purpose**: prevent reuse conflicts on a swapchain image (the swapchain image count may be ≥ FIF)
- **Signaler**: the GPU when `vkQueueSubmit` completes (reusing the `inFlightFence` handle)
- **Waiter**: the CPU when `vkAcquireNextImageKHR` returns the same `imageIndex` (step 4)
- **Scenario**: even if slot 0 is idle, if `vkAcquireNextImageKHR` returns an image still in use by a slot 1 submission, we must still wait for that image to be released

#### 9.5.2 Semaphore — Synchronization Between GPU and GPU

A Semaphore only carries a signal on the GPU side; the CPU cannot query or wait on it. The current implementation has only one signal chain:

```
Submit submits commands
    │ (GPU executes rendering → signals renderFinishedSem[imageIndex])
    ▼
Present presents the image
    │ (presentation engine waits for renderFinishedSem[imageIndex] → displays to screen)
    ▼
```

**`renderFinishedSem[N]`** — render finished semaphore (N = number of swapchain images):
- **Signaler**: all commands submitted by the GPU have finished executing (the `pSignalSemaphores` of `vkQueueSubmit`)
- **Waiter**: the Vulkan presentation engine (the `pWaitSemaphores` of `vkQueuePresentKHR`)
- **Why per image rather than per frame**: the image count may be larger than FIF; per-image allocation guarantees that the same semaphore is not
  signaled again by the next submit before the previous present has consumed it (VUID-semaphore reuse conflict)
- **Effect**: ensures the display engine does not start scanning out the image before rendering is fully complete

#### 9.5.3 Why Are These Synchronization Primitives Needed?

| Synchronization point | Direction | Without this synchronization... |
|--------|------|---------------|
| `inFlightFence` | CPU ← GPU | The CPU might submit frames far faster than the GPU, causing the command pool/UBO/descriptor pool to grow without bound or even to overwrite data still in use |
| `acquireFence` | CPU ← presentation engine | The CPU might start recording/submitting while the image is not yet available (this implementation chooses host synchronization instead of a GPU semaphore wait) |
| `imagesInFlight` | CPU ← GPU | `vkAcquireNextImageKHR` might return an image still being rendered by the previous frame, producing rendering tearing |
| `renderFinishedSem` | presentation engine ← GPU | The presentation engine might start scanning the image to the screen before rendering completes, producing visual tearing |

### 9.6 CPU-GPU Parallel Timeline

The following shows the complete pipeline timing with `MAX_FRAMES_IN_FLIGHT = 2`:

```
Timeline →

Slot 0: ─────────────────────────────────────────────────────────
        [CPU: WaitFence0]  [CPU: Record]            [CPU: WaitFence0]
                                                          │
        [GPU:               Acquire0→Submit0→Present0    │
              ─────────────────═══════════════════════    │
                            rendering in progress (Frame N)   │  Fence0 signaled
                                                          │
        ═══════════════════════════════════════════════════

Slot 1: ─────────────────────────────────────────────────────────
              [CPU: WaitFence1]  [CPU: Record]            [CPU: WaitFence1]
                                                                  │
              [GPU:               Acquire1→Submit1→Present1       │
                    ─────────────────══════════════════════════   │
                                   rendering in progress (Frame N+1)   │  Fence1 signaled
                                                                  │
        ═══════════════════════════════════════════════════════════

Frame N:   ├─ CPU record  ├─ GPU render (overlaps N+1 CPU record) ──────┤
Frame N+1:               ├─ CPU record  ├─ GPU render (overlaps N+2 CPU record) ──────┤

Legend:  [CPU: xxx] = CPU thread activity    ═══ = GPU execution    --- = idle/wait
```

**Key observations**:
- With FIF=2 the CPU can run at most 1 frame ahead of the GPU. When the CPU finishes recording Frame N+1 and returns to slot 0 (Frame N+2), it must wait for Frame N's GPU rendering to complete
- While the GPU renders Frame N, the CPU is recording Frame N+1's commands — **CPU/GPU pipeline overlap is achieved**
- If the GPU is faster than the CPU (the common case), `inFlightFence` returns immediately in step 1 (already signaled), with no wait overhead

### 9.7 Swapchain Recreation Flow

Swapchain recreation is involved in three paths within the frame loop:

#### 9.7.1 Trigger Conditions

| Source | Trigger condition | Propagation |
|------|----------|----------|
| SDL window resize event | User drags the window / toggles fullscreen | `VulkanRuntime.requestResize()` → `reshapeRequested.set(true)` |
| `VulkanFrameDriver` return | `vkAcquireNextImageKHR` returns `VK_ERROR_OUT_OF_DATE_KHR` | `FrameResult.NEEDS_SWAPCHAIN_RECREATE` |
| `VulkanFrameDriver` return | `vkQueuePresentKHR` returns `VK_ERROR_OUT_OF_DATE_KHR` or `VK_SUBOPTIMAL_KHR` | `FrameResult.NEEDS_SWAPCHAIN_RECREATE` |
| `VulkanFrameDriver` return | `vkAcquireNextImageKHR` returns `VK_SUBOPTIMAL_KHR` | `FrameResult.NEEDS_SWAPCHAIN_RECREATE` |

**Note**: `VK_SUBOPTIMAL_KHR` means the image is still usable but the swapchain properties no longer match (e.g. the window size changed while the presentation engine can still accept the current image). The current implementation treats this as a recreation condition too, ensuring the best configuration is always used.

#### 9.7.2 Recreation Execution (`VulkanRuntimeLifecycle.recreateSwapchain()`)

**File**: `runtime/VulkanRuntimeLifecycle.java` (`recreateSwapchain`)

```
recreateSwapchain()
  │
  ├─ Get the window framebuffer size → if zero, set reshapeRequested and return
  │
  ├─ On-demand query of the surface extent bounds (C5) → if out of bounds, set reshapeRequested again and postpone to the next frame
  │
  ├─ renderTargetManager.recreate(fbW, fbH, sRGB)
  │   ├─ Destroy the old VkImageView (swapchain image views)
  │   ├─ Destroy the old depth resources (VkImage + VkImageView + VkDeviceMemory)
  │   ├─ Destroy the old VkSwapchainKHR
  │   ├─ Create the new VkSwapchainKHR (per the current window size)
  │   ├─ Acquire the new swapchain images
  │   ├─ Create the new VkImageView
  │   └─ Create the new depth buffer resources
  │
  ├─ refreshDefaultPassKey() → re-resolve the main window MSAA sample count (resolveMainSamples)
  ├─ pipelineManager.setDefaultPassKey(defaultPassKey)
  │
  └─ commands.ensureForSwapchain(swapchain.getImageCount())
      └─ If the image count changed → destroy the old command pool + create a new command pool + allocate new command buffers
```

**Interaction with the frame loop**:
- Recreation is triggered inside the frame loop (after step 6 returns), not on an asynchronous thread
- After recreation, the current frame's Acquire/Submit/Present have already been skipped due to the error, and the next frame renders normally with the new swapchain
- `VulkanCommands.ensureForSwapchain()` ensures the number of command buffers matches the new swapchain's image count

### 9.8 Framerate Control and Vsync Modes

Framerate control is split into two independent layers: **GPU-side present mode** and **CPU-side framerate limiting**.

#### 9.8.1 GPU Side — VkPresentMode

**File**: `swapchain/VulkanSwapchain.java` + `context/VkContext.choosePresentMode()`

| jME3 `vsync` | Vulkan present mode | Behavior |
|---------------|-------------------|------|
| `true` | `VK_PRESENT_MODE_FIFO_KHR` | Wait for vertical sync (VBlank); no tearing; max framerate = monitor refresh rate |
| `false` | `VK_PRESENT_MODE_IMMEDIATE_KHR` | Present immediately; tearing possible; framerate not limited by the monitor |
| `false` (IMMEDIATE unsupported) | `VK_PRESENT_MODE_MAILBOX_KHR` | No tearing but old frames are dropped; framerate not limited by the monitor |
| `false` (neither supported) | `VK_PRESENT_MODE_FIFO_KHR` | Fall back to vsync behavior |

Explicit override: `-Djme3.vulkan.present=fifo|mailbox|immediate`. When the requested mode is unsupported, a
WARNING is logged and it returns to the default chain; the actually selected mode can be found in the startup log and the `[stats] frame ... images=` line.

`VK_PRESENT_MODE_FIFO_KHR` is the only present mode the Vulkan specification requires to be supported. With vsync on, `vkQueuePresentKHR` blocks internally until VBlank, and the queue depth is decided by the driver (usually 2-3 frames).

#### 9.8.2 CPU Side — FrameLimiter.sync()

**File**: `util/FrameLimiter.java`

`FrameLimiter.sync()` is a CPU framerate limiter independent of GPU synchronization, called at the end of `VulkanContext.runLoop()`. It uses an adaptive two-step strategy:

```
Phase 1: Sleep (Thread.sleep)
  ├─ Loop sleep(1ms) until the remaining time < average sleep cost
  └─ Adaptive learning: sleepDurations tracks the actual cost of each sleep

Phase 2: Yield (Thread.yield)
  ├─ Loop Thread.yield() until the remaining time < average yield cost
  └─ Adaptive learning: yieldDurations tracks the actual cost of each yield

Schedule the next frame:
  └─ nextFrame = max(nextFrame + 1/fps, currentTime)
     └─ Avoid a burst catch-up after a long pause
```

**Relationship with GPU synchronization**:
- `FrameLimiter.sync()` only provides extra CPU-side delay when the CPU reaches the end of a frame too quickly
- If the GPU is slow (`vkWaitForFences` already consumed a lot of time), `FrameLimiter.sync()` may need no wait (the remaining time is already ≤ 0)
- If the GPU is fast (the Fence is immediately available), `FrameLimiter.sync()` limits the framerate by CPU sleeping, avoiding busy-spin consumption

#### 9.8.3 Combined Scenarios of Vsync and Target Framerate

| vsync | targetFramerate | Actual framerate limit | Behavior |
|-------|-----------------|-------------|------|
| `true` | 0 (unlimited) | Monitor refresh rate | Framerate limited only by GPU-side FIFO |
| `true` | 60 | min(60, refresh rate) | Double limiting: FIFO + CPU sleep |
| `false` | 0 | Unlimited | Runs at full speed (possibly very high FPS) |
| `false` | 60 | 60 FPS | Framerate limited only by CPU-side FrameLimiter.sync(60) |

### 9.9 Deferred Release

When the application layer requests destruction of a GPU resource (such as `deleteShader()`, `deleteFrameBuffer()`, or the old VBO produced by ring-slot growth/rebuild during a Mesh update),
the resource cannot be destroyed immediately — the GPU may still be using it in the previous frame's rendering.
`VulkanDeferredReleaseQueue` safely releases resources in `onFrameSlotBegin()` through a frame slot bucket architecture,
guaranteeing that the GPU usage period has ended. See [§25 Deferred Release Queue](#25-deferred-release-queue).

---

## 10. Command Buffer Management

### 10.1 DrawExecutor State Cache Optimizations

When executing draw commands, `DrawExecutor` caches the previously bound state to avoid redundant Vulkan API calls:

```
DrawExecutor
  ├─ lastPipelineKey: VkPipelineKey       ← pipeline key bound last time (compared via equals)
  ├─ lastBoundSets: long[]                ← descriptor set handles bound last time (reset on pipeline switch)
  ├─ lastBindResult: DescriptorBindResult ← the same object on a fast-path hit, skipping redundant binding
  ├─ viewportState: ViewportScissorState  ← viewport/scissor state manager
  │
  └─ executeList(cmd, stack, frameIndex, frame, list, w, h)
      ├─ for each DrawCmd:
      │   ├─ viewport/scissor → viewportState.apply*(cmd, ...)  ← Y-axis flip + state deduplication
      │   ├─ profileBegin? → vkCmdWriteTimestamp(TOP_OF_PIPE)
      │   ├─ merged branch (autoInstance + unionIsInstanceSsbo only, §37)
      │   ├─ pipeline changed? → vkCmdBindPipeline() + resetLastBoundSetsForPipeline()
      │   ├─ allocate/write Per-Draw UBO (or push constant)
      │   ├─ bind DescriptorSets → vkCmdBindDescriptorSets or SparseSetBinder
      │   ├─ bind Vertex/Index Buffers
      │   └─ vkCmdDraw() / vkCmdDrawIndexed()
      └─ per-frame reset: ViewportScissorState.reset() + DescriptorSetBinder.beginFrame()
```

**Optimization results**:
- `ViewportScissorState`: caches viewport/scissor rectangle state and emits Vulkan commands only when it changes; Y-axis coordinate flip (the Vulkan origin is at the bottom left)
- Pipeline-level cache: comparison via `lastPipelineKey.equals(dc.pipelineKey)`, the same pipeline skips `vkCmdBindPipeline()`
- `lastBoundSets`: cleared when the pipeline changes, the new pipeline is forced to rebind; within the same pipeline `SparseSetBinder` splits the bindings by window
- **Binding result identity reuse** (§14.2c): on a fast-path hit `DefaultDescriptorSetBinder` returns the same
  `DescriptorBindResult`, and `DrawExecutor` uses that to skip `vkCmdBindDescriptorSets` entirely
- In conjunction with DrawQueue's sorting strategy (sort by pipeline hash first), maximizing state reuse

### 10.2 VulkanCommands

`VulkanCommands` manages the complete lifecycle of the command pool (VkCommandPool) and command buffers (VkCommandBuffer):

```
VulkanCommands
  ├─ commandPool: long              ← command pool handle
  ├─ drawCmds: VkCommandBuffer[]    ← one command buffer per swapchain image
  │
  ├─ init()                         ← create the command pool
  ├─ ensureForSwapchain(imageCount) ← ensure the command buffer count matches the swapchain
  │   └─ destroy and recreate the command pool when the count changes (simple and safe strategy)
  ├─ beginRecording(imageIndex)     ← reset and begin recording
  ├─ endRecording(imageIndex)       ← end recording
  └─ destroy()                      ← destroy the command pool
```

### 10.3 Command Pool Configuration

| Parameter | Value | Description |
|------|-----|------|
| `queueFamilyIndex` | Graphics queue family | The command pool is bound to the graphics queue |
| `flags` | `RESET_COMMAND_BUFFER_BIT` | Allows individual command buffers to be reset |
| `level` | `PRIMARY` | Primary command buffer |

### 10.4 Interplay with Swapchain Rebuilds

When a swapchain rebuild changes the image count, `VulkanCommands.ensureForSwapchain()` will:
1. destroy the old command pool (implicitly releasing all command buffers)
2. create a new command pool
3. allocate the command buffer array according to the new image count

### 10.5 DefaultFrameRecorder Recording Order

`DefaultFrameRecorder.recordFrame()` records all Vulkan commands for a frame in the following strict order (**one pass per render target**, no longer a single global pass):

```
recordFrame(cmd, swapchainIndex, frameIndex, frame)
  │
  ├─ 1. Frame-level reset
  │     ├─ stats.beginFrame()
  │     ├─ frame.descriptors.beginFrame(frameIndex)   ← reset the per-frame descriptor pool
  │     └─ drawExecutor.beginFrame(frameIndex)        ← clear binding/viewport caches
  │
  ├─ 2. Split the DrawQueue by render target and sort it
  │     └─ drawQueue.precomputeAndSort(frame)
  │         ├─ target (FrameBuffer, layer/level) change → new RenderPass
  │         ├─ opaque in ascending sortKey order; transparent keeps submission order
  │         └─ stats profile task first/last draw
  │
  ├─ 3. Whole-frame GPU timestamp begin (frame slot)
  │     └─ GpuTaskProfiler.beginFrame() + markProfileTasks()
  │
  ├─ 4. Execute compute commands (before all passes)
  │     └─ drawExecutor.executeComputeList()
  │         ├─ storage image → GENERAL
  │         ├─ bind ComputePipeline / DescriptorSets / push constants
  │         ├─ vkCmdDispatch()
  │         └─ storage image → SHADER_READ_ONLY_OPTIMAL
  │
  ├─ 5. For each non-empty RenderPass:
  │     ├─ beginPass():
  │     │   ├─ transition color/depth attachment layouts
  │     │   ├─ main window MSAA? → attachments point at the per-slot MSAA texture
  │     │   ├─ vkCmdBeginRenderingKHR()
  │     │   └─ clear color/depth/stencil according to pass.flag
  │     ├─ executeList(pass.opaque)        ← after sorting
  │     ├─ executeList(pass.transparent)   ← original order
  │     ├─ vkCmdEndRenderingKHR()
  │     └─ endPass():
  │         ├─ offscreen MRT: MSAA resolve attachment by attachment
  │         └─ main window MSAA: resolveToSwapchain()
  │             (MSAA → TRANSFER_SRC, swapchain → TRANSFER_DST, vkCmdResolveImage, then restore)
  │
  ├─ 6. Execute FrameBuffer copy commands
  │     └─ drawExecutor.executeCopyList()
  │         ├─ MSAA: vkCmdResolveImage()
  │         └─ non-MSAA: vkCmdBlitImage()
  │
  ├─ 7. Swapchain image → PRESENT_SRC_KHR
  │
  └─ 8. Whole-frame GPU timestamp end + drawQueue.clear()
```

---

## 11. Shader Compilation and SPIR-V Reflection

### 11.1 Shader Compilation Pipeline

```
GLSL source (String)
    │
    ├─ ShadercUtil.glslToSpirvFromString()   ← Shaderc compile utility (split out of VKUtil)
    │   └─ Shaderc compilation
    │       ├─ input: GLSL source + Stage
    │       ├─ preprocessing: strip the original #version directive, prepend #version 450
    │       ├─ target environment: shaderc_target_env_vulkan / shaderc_env_version_vulkan_1_2
    │       ├─ target SPIR-V: shaderc_spirv_version_1_4
    │       ├─ optimization level: shaderc_optimization_level_zero (keep variable names for reflection)
    │       └─ output: SPIR-V binary (ByteBuffer)
    │
    ├─ vkCreateShaderModule(spirv)
    │   └─ create the VkShaderModule handle
    │
    └─ ShaderArtifact wrapper
        ├─ module: long (VkShaderModule handle)
        ├─ spirv: ByteBuffer (read-only copy of the SPIR-V bytecode)
        ├─ sourceHash: int (GLSL source hash, used for deduplication and caching)
        └─ stage: int (VK_SHADER_STAGE_*)
```

**Key ShadercUtil configuration**:
| Parameter | Value | Description |
|------|-----|------|
| Target environment | `shaderc_target_env_vulkan` | Vulkan shader |
| Environment version | `shaderc_env_version_vulkan_1_2` | Vulkan 1.2 |
| SPIR-V version | `shaderc_spirv_version_1_4` | SPIR-V 1.4 |
| Optimization level | `shaderc_optimization_level_zero` | No optimization (keep variable names for reflection) |
| Prepended version | `#version 450` | Automatically injected, replacing the original #version |

**GLSL source preprocessing**: strips the user's original `#version` directive and uniformly replaces it with `#version 450`.
This ensures all GLSL sources compile correctly in the Vulkan environment.

### 11.2 VulkanShaders Caching Mechanism

```java
// cache key: (stage << 32) ^ glslHashCode
Map<Long, ShaderArtifact> shaderCache

// lookup flow:
getOrCreateArtifactFromRawGlsl(glsl, stage, debugName)
  ├─ compute key = (stage << 32) ^ glsl.hashCode()
  ├─ query the in-process shaderCache → return directly on hit
  ├─ SpirvDiskCache.load(stage, glsl) → on hit createModule directly (skip compilation)
  └─ on miss:
      ├─ ShadercUtil.glslToSpirvFromString(glsl, debugName, stage)
      ├─ cloneDirect(spirv) → keep a read-only copy
      ├─ SpirvDiskCache.save(stage, glsl, spirv)
      ├─ createModule(spirv) → create the VkShaderModule
      ├─ create the ShaderArtifact
      └─ store into shaderCache
```

### 11.3 SPIR-V Reflection System

`SpirvReflector` uses the SPIRV-Cross (spvc) library to parse the shader binary; internally `SpirvStageParser` parses the SPIR-V of each stage, and then `BindingMerger` merges the results of the five graphics stages (VS/TCS/TES/GS/FS):

```
SPIR-V bytecode
    │
    ├─ spvc_context_create()
    ├─ spvc_context_parse_spirv() → IR syntax tree
    ├─ spvc_context_create_compiler(BACKEND_NONE)
    ├─ spvc_compiler_create_shader_resources()
    │
    ├─ extract UNIFORM_BUFFER → "UNIFORM_BUFFER_DYNAMIC"
    ├─ extract SAMPLED_IMAGE → "COMBINED_IMAGE_SAMPLER"
    ├─ extract SEPARATE_IMAGE → "COMBINED_IMAGE_SAMPLER"
    ├─ extract STORAGE_BUFFER → "STORAGE_BUFFER"
    ├─ extract STORAGE_IMAGE → "STORAGE_IMAGE"
    ├─ extract PUSH_CONSTANT → compute size
    ├─ extract UBO members → name/offset/size
    └─ extract STAGE_INPUT (vertex shader only) → location/name/component count
    │
    ├─ spvc_context_destroy()
    │
    └─ VkReflectionResult
        ├─ mergedBindings: DescriptorBinding[] (merged across stages)
        ├─ uboMembers: UboMember[] (deduplicated)
        ├─ pushConstantRanges: PushConstantRangeInfo[]
        └─ stageInputs: StageInput[] (vertex stage only)
```

### 11.4 Reflection Result Data Structures

**DescriptorBinding**:
| Field | Type | Description |
|------|------|------|
| `set` | `int` | Descriptor Set index |
| `binding` | `int` | Binding index within the Set |
| `type` | `String` | Resource type (UNIFORM_BUFFER_DYNAMIC / COMBINED_IMAGE_SAMPLER / STORAGE_BUFFER / STORAGE_IMAGE) |
| `stageFlags` | `int` | Shader stage flags (VERTEX \| TESS \| GEOM \| FRAGMENT) |
| `name` | `String` | Variable name |
| `descriptorCount` | `int` | Array length (`sampler2D m_Tex[4]` → 4; 1 for non-arrays) |

**UboMember**:
| Field | Type | Description |
|------|------|------|
| `blockName` | `String` | UBO block name |
| `memberName` | `String` | Member variable name |
| `offset` | `int` | Absolute byte offset (including the block base address) |
| `size` | `int` | Member size (bytes) |

**StageInput**:
| Field | Type | Description |
|------|------|------|
| `location` | `int` | layout(location = X) |
| `name` | `String` | Variable name |
| `components` | `int` | Number of vector components |
| `baseType` | `int` | Base type ID |

**PushConstantMember** (used by `VkPushConstantLayout` after partitioning by `VulkanShaderNormalizer`):
| Field | Description |
|------|------|
| `blockName` / `memberName` | push constant block name and member name |
| `offset` / `size` | byte offset and size within the block |
| Total size | when it exceeds `maxPushConstantsSize` (or contains arrays), falls back to the UBO path (§14.2b) |

### 11.5 Binding Merge Strategy

When the vertex shader and the fragment shader reference the same `(set, binding, type)`:
- merged into a single `DescriptorBinding`
- `stageFlags` are merged with bitwise or (`|`)
- ensures that a SetLayout is created only once for the same Descriptor binding

---

## 12. Pipeline State Management

### 12.1 VkPipelineKey

`VkPipelineKey` is the unique identifier of the pipeline state and contains all parameters that affect the creation of a VkGraphicsPipeline:

| Field | Type | Description |
|------|------|------|
| `shaderKey` | `VkShaderKey` | Five-stage hash combination + `VkVariantKey` |
| `passKey` | `PassKey` | Render pass (color format array/depth format/sample count) |
| `cullMode` | `int` | Vulkan cull mode (VK_CULL_MODE_*) |
| `depthTest` / `depthWrite` | `boolean` | Depth test/write (taken directly from `RenderState`; forcibly disabled on the pipeline side when there is no depth attachment) |
| `depthCompareOp` | `int` | Depth compare operation (VK_COMPARE_OP_*) |
| `colorWrite` | `boolean` | Color write mask (false → depth only, used for shadow maps) |
| `polyOffsetEnabled` / `polyOffsetFactor` / `polyOffsetUnits` | `boolean` / `float` | Polygon offset (`depthBias*`) |
| `topology` | `Mesh.Mode` | Primitive topology (`Patch` → `PATCH_LIST`) |
| `patchControlPoints` | `int` | Patch control point count for TCS/TES; 0 for non-patch topologies |
| `blendMode` | `RenderState.BlendMode` | Blend mode (`blendEnable=false` when Off) |
| `blendSrcRgb` / `blendDstRgb` / `blendSrcAlpha` / `blendDstAlpha` | `RenderState.BlendFunc` | Source/destination blend factors for color/alpha |
| `blendEquation` / `blendEquationAlpha` | `RenderState.BlendEquation[Alpha]` | Blend equations |
| `vertexLayoutMask` | `long` | Vertex type bitmask (each bit corresponds to a VertexBuffer.Type) |
| `vertexBoundMask` | `long` | Bits of the attributes actually provided by the mesh (attributes not provided use a stride=0 constant binding) |
| `vertexComponentCounts` | `int[]` | Component count for each vertex type |
| `vertexLocations` | `int[]` | Shader location for each vertex type |
| `stencil` | `StencilState` | Stencil test (fail/depthFail/pass/func/ref/mask for front and back faces) |
| `wireframe` | `boolean` | Wireframe mode (requires device `fillModeNonSolid`) |
| `lineWidth` | `float` | Line width (forced to 1.0 when the device lacks `wideLines`) |
| `alphaToCoverage` | `boolean` | Alpha To Coverage toggle |

The `activeTypes()` method: extracts the ordinal array of all enabled types from the `vertexLayoutMask` bitmask,
and caches the result inside the object (avoiding `DrawExecutor` allocating an `int[]` per draw).

### 12.2 Graphics Pipeline Creation Parameters

`VulkanPipeline.createGraphicsPipeline()` builds a complete `VkGraphicsPipelineCreateInfo` from `VkPipelineKey`:

```
VkGraphicsPipelineCreateInfo
  ├─ pNext: VkPipelineRenderingCreateInfoKHR (Dynamic Rendering)
  │   ├─ colorAttachmentCount / pColorAttachmentFormats (PassKey color array)
  │   └─ depthAttachmentFormat / stencilAttachmentFormat
  │       (stencilAttachmentFormat = same depth format when stencil bits are present, otherwise UNDEFINED)
  ├─ stages: [VERTEX, TCS?, TES?, GEOM?, FRAGMENT] (ShaderModule + "main")
  ├─ pTessellationState: patchControlPoints (only when TCS/TES are present)
  ├─ vertexInputState:
  │   ├─ bindingDescriptions: one binding per attribute; stride = componentCount*4;
  │   │   `Type.InstanceData` → VK_VERTEX_INPUT_RATE_INSTANCE
  │   └─ attributeDescriptions: >vec4 (such as mat4) split into several consecutive entries, offset increasing by 16B;
  │       attributes not provided by the mesh use a stride=0 constant binding (default (0,0,0,1))
  ├─ inputAssembly:
  │   ├─ topology from key.topology (Patch → PATCH_LIST)
  │   └─ primitiveRestartEnable: true only for LineStrip/TriangleStrip/Fan
  ├─ viewportState: viewportCount=1, scissorCount=1 (dynamic)
  ├─ rasterizationState:
  │   ├─ lineWidth = key.lineWidth (1.0 when the wideLines feature is absent, and never below 1.0)
  │   ├─ cullMode: from key.cullMode
  │   ├─ frontFace: VK_FRONT_FACE_COUNTER_CLOCKWISE (jME3 default)
  │   ├─ polygonMode: wireframe ? LINE : FILL (wireframe requires fillModeNonSolid)
  │   └─ depthBiasEnable/Factor/Slope: from polygonOffset
  ├─ multisampleState:
  │   ├─ rasterizationSamples: from passKey.samples
  │   └─ alphaToCoverageEnable: from key.alphaToCoverage
  ├─ depthStencilState:
  │   ├─ depthTestEnable = hasDepth && key.depthTest
  │   ├─ depthWriteEnable = hasDepth && key.depthWrite
  │   ├─ depthCompareOp: from key.depthCompareOp
  │   ├─ stencilTestEnable: key.stencil.enabled && the depth format contains stencil bits
  │   └─ front/back stencil op/func/compareMask/writeMask/reference
  ├─ colorBlendState:
  │   ├─ colorWriteMask: key.colorWrite ? RGBA : 0
  │   ├─ blendEnable = key.blendMode != Off
  │   ├─ src/dst factors and color/alpha equations from key.blend*
  │   └─ logic op is the default (not enabled)
  ├─ dynamicState: VIEWPORT, SCISSOR
  ├─ layout: PipelineLayout (with DescriptorSetLayouts + PushConstants)
  └─ renderPass: VK_NULL_HANDLE (not needed by Dynamic Rendering)
```

**Five-stage graphics pipeline**: `ShaderStageSet` holds the source and hash of VS/TCS/TES/GS/FS;
`VulkanPipeline` dynamically creates 2~5 `VkPipelineShaderStageCreateInfo` entries according to the stages that
actually exist. TCS/TES must come in pairs, and the mesh must be `Mesh.Mode.Patch`;
`VkPipelineTessellationStateCreateInfo.patchControlPoints` comes from `mesh.getPatchVertexCount()`.
The geometry shader (GS) is an optional stage and is not supported by MoltenVK/Metal,
so `Caps.GeometryShader` is never declared on macOS.

**Blend mapping** (uses jME `RenderState` factors/equations directly, `BlendMode.Off` disables blending):

| jME `BlendFunc` | Vulkan `VkBlendFactor` |
|---|---|
| Zero | `VK_BLEND_FACTOR_ZERO` |
| One | `VK_BLEND_FACTOR_ONE` |
| Src_Color | `VK_BLEND_FACTOR_SRC_COLOR` |
| One_Minus_Src_Color | `VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR` |
| Dst_Color | `VK_BLEND_FACTOR_DST_COLOR` |
| One_Minus_Dst_Color | `VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR` |
| Src_Alpha | `VK_BLEND_FACTOR_SRC_ALPHA` |
| One_Minus_Src_Alpha | `VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA` |
| Dst_Alpha | `VK_BLEND_FACTOR_DST_ALPHA` |
| One_Minus_Dst_Alpha | `VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA` |
| Src_Alpha_Saturate | `VK_BLEND_FACTOR_SRC_ALPHA_SATURATE` |

`BlendEquation`: `Add` / `Subtract` / `ReverseSubtract` / `Min` / `Max` →
`VK_BLEND_OP_*`; when `BlendEquationAlpha` is unspecified it inherits the color equation.

**Depth compare operation mapping**:
| jME3 DepthFunc | Vulkan VkCompareOp |
|----------------|-------------------|
| Never | VK_COMPARE_OP_NEVER |
| Less | VK_COMPARE_OP_LESS |
| LessOrEqual | VK_COMPARE_OP_LESS_OR_EQUAL |
| Greater | VK_COMPARE_OP_GREATER |
| GreaterOrEqual | VK_COMPARE_OP_GREATER_OR_EQUAL |
| Equal | VK_COMPARE_OP_EQUAL |
| NotEqual | VK_COMPARE_OP_NOT_EQUAL |
| Always | VK_COMPARE_OP_ALWAYS |

**Cull mode mapping**:
| jME3 FaceCullMode | Vulkan VkCullModeFlags |
|-------------------|-----------------------|
| Off | VK_CULL_MODE_NONE |
| Back | VK_CULL_MODE_BACK_BIT |
| Front | VK_CULL_MODE_FRONT_BIT |
| FrontAndBack | VK_CULL_MODE_FRONT_BIT \| VK_CULL_MODE_BACK_BIT |

### 12.3 PassKey

`PassKey` encapsulates the format configuration of a render pass:

| Field | Description |
|------|------|
| `colorFormats[]` / `colorCount` | Format and count of each color attachment (MRT) |
| `depthFormat` | Depth attachment format (`VK_FORMAT_UNDEFINED` = no depth) |
| `samples` | Multisample count |

`PassKey.getColorFormat(i)` fetches the format by attachment index; the sample count of both main-window MSAA and
offscreen FBOs goes through `PassKey.samples`, so pipelines are automatically distinguished by `rasterizationSamples` (§35.5).

### 12.4 Pipeline Cache

`VulkanPipelineManager` caches created pipelines keyed by `VkPipelineKey`:
- draw calls with the same parameters reuse the same VkPipeline
- avoids recompiling shaders and creating pipeline objects repeatedly

### 12.5 VulkanPipelineManager Multi-Cache Architecture

`VulkanPipelineManager` maintains several independent caches internally and collaborates through `PipelineLayoutFactory` and `BindingPlanBuilder`:

```
VulkanPipelineManager
  │
  ├─ pipelineCache: Map<VkPipelineKey, VulkanPipeline>
  │   └─ graphics pipeline cache (VkPipeline handles)
  │
  ├─ computePipelineCache: Map<VkComputePipelineKey, VulkanPipeline>
  │   └─ compute pipeline cache
  │
  ├─ layoutFactory: PipelineLayoutFactory
  │   ├─ layoutCache: Map<VkPipelineLayoutSignature, Long>
  │   │   └─ pipeline layout cache (same layout signature shares a PipelineLayout)
  │   └─ descriptorSetLayoutCache: Map<SetLayoutSignature, Long>
  │       └─ descriptor set layout cache (binding signature deduplication)
  │
  ├─ vertexResolver: VertexLayoutResolver
  │   └─ cache: Map<(vertHash<<32)|fragHash, VkVertexInputInfo>
  │
  ├─ pipelineBindingPlanCache / computeBindingPlanCache
  │   └─ PipelineDescriptorBindingPlan (built by BindingPlanBuilder)
  ├─ pipelineParamPlanCache
  │   └─ ParamBindingPlan
  ├─ pipelineUboLayoutCache / computeUboLayoutCache
  │   └─ VkUboLayout (including members after push constant trim)
  └─ pipelinePushConstantLayoutCache / pipelinePushConstantSize / pipelineHasPushConstants
      └─ VkPushConstantLayout and query fast paths
```

**Pipeline creation collaboration flow**:

```
getOrCreatePipeline(key)
  ├─ 1. look up pipelineCache by key → return on hit
  ├─ 2. compile/obtain ShaderArtifact
  ├─ 3. SPIR-V reflection → VkReflectionResult
  ├─ 4. PipelineLayoutFactory:
  │   ├─ build VkPipelineLayoutSignature
  │   ├─ buildSetLayoutsForSignature() → long[] descriptorSetLayouts
  │   └─ createPipelineLayoutWithPushConstants() → pipelineLayout
  ├─ 5. VertexLayoutResolver: build VkVertexInputInfo
  ├─ 6. BindingPlanBuilder:
  │   ├─ buildParamBindingPlan() → ParamBindingPlan
  │   └─ buildPipelineBindingPlan() → PipelineDescriptorBindingPlan
  ├─ 7. new VulkanPipeline() + pipeline.init()
  └─ 8. store into pipelineCache
```

### 12.6 PipelineLayoutFactory

`PipelineLayoutFactory` is responsible for creating and caching `VkDescriptorSetLayout` and `VkPipelineLayout`:

**Descriptor set layout creation**:
```
getOrCreateDescriptorSetLayout(setIndex, bindings):
  ├─ look up the cache by SetLayoutSignature (binding list)
  ├─ on miss:
  │   ├─ build VkDescriptorSetLayoutBinding[] (binding/descriptorType/count/stageFlags)
  │   └─ vkCreateDescriptorSetLayout()
  └─ store into descriptorSetLayoutCache
```

**Pipeline layout creation**:
```
createPipelineLayoutWithPushConstants(sig, setLayouts[]):
  ├─ build VkPipelineLayoutCreateInfo
  ├─ if sig.pushConstants is non-empty → build VkPushConstantRange[] (offset/size/stageFlags)
  └─ vkCreatePipelineLayout()
```

**Descriptor type string → Vulkan enum mapping**:
| String | VkDescriptorType |
|--------|-----------------|
| `UNIFORM_BUFFER_DYNAMIC` | `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC` |
| `UNIFORM_BUFFER` | `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER` |
| `STORAGE_BUFFER` | `VK_DESCRIPTOR_TYPE_STORAGE_BUFFER` |
| `STORAGE_IMAGE` | `VK_DESCRIPTOR_TYPE_STORAGE_IMAGE` |
| `COMBINED_IMAGE_SAMPLER` | `VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER` |

### 12.7 Vertex Input Mapping and VertexLayoutResolver

`VertexLayoutResolver` normalizes the `StageInput.name` produced by SPIR-V reflection (stripping the `in` / `a_` /
`a` / `m_` / `m` prefixes and lowercasing it) and then maps it to jME3's `VertexBuffer.Type`:

| GLSL input name (after normalization) | jME3 VertexBuffer.Type |
|---------------|------------------------|
| `position` / `pos` | `Position` |
| `texcoord` / `texcoord0` / `uv` / `uv0` | `TexCoord` |
| `color` / `colour` | `Color` |
| `normal` / `norm` | `Normal` |
| `tangent` / `tan` | `Tangent` |
| `binormal` | `Binormal` |
| `boneweight` / `boneindex` | `BoneWeight` / `BoneIndex` |
| `hwboneweight` / `hwboneindex` | `HWBoneWeight` / `HWBoneIndex` |
| `texcoord2..8` / `uv2..8` | `TexCoord2..8` |
| `instancedata` | `InstanceData` |
| `size` | `Size` |
| `morphtarget<N>` | `MorphTarget0 + N` |

Names that fail to map are ignored (that location does not enter the vertex input description). `buildVertexInputInfo()`:
- extracts the location, name and component count of each stageInput
- sorts by location in ascending order (guaranteeing a stable VS input order)
- converts the component count into a `VkFormat` (1→R32_SFLOAT, 2→R32G32_SFLOAT, 3→R32G32B32_SFLOAT, 4→R32G32B32A32_SFLOAT)
- the layout cache key is `(vertHash, fragHash)`, not the shader object

### 12.8 Shader Variant System

**VkVariantKey** controls shader variant toggles and affects the `#define` macros injected by the Shader Adapter:

| Field | Type | Description |
|------|------|------|
| `hasColorMap` | `boolean` | Whether there is a color map (injects `#define HAS_COLORMAP`) |
| `hasColor` | `boolean` | Whether there are vertex colors (injects `#define HAS_COLOR`) |
| `hasLightMap` | `boolean` | Whether there is a light map (injects `#define HAS_LIGHTMAP`) |

**VkShaderKey** = `(vertHash, tescHash, teseHash, geomHash, fragHash, variant)` — the unique identifier of a shader combination
(the hash of a non-existent stage is 0; the old 3-argument constructor is equivalent to `(vert, 0, 0, 0, frag, variant)`)

---

## 13. Descriptor Binding System

### 13.1 Architecture Overview

The descriptor binding system uses a **Plan-Driven** architecture. Its core logic is: **reflection $\rightarrow$ plan $\rightarrow$ resolve $\rightarrow$ bind**.
The system automatically builds binding plans from SPIR-V reflection results and performs layered caching according to resource update frequency (semantics), minimizing the number of `vkUpdateDescriptorSets` calls.

```
┌───────────────────────────────────────────────────────────────┐
│                   DescriptorSetBinder (interface)             │
│   bindForDraw() / bindForCompute() → DescriptorBindResult     │
└───────────────────────────┬───────────────────────────────────┘
                            │
┌───────────────────────────▼───────────────────────────────────┐
│                   DefaultDescriptorSetBinder                  │
│  ├─ PipelineDescriptorBindingPlan (plan from reflection)      │
│  ├─ PlanDrivenSetResolver (resolves + writes per the plan)    │
│  │   ├─ per-frame isolated MaterialSet cache                  │
│  │   └─ per-frame isolated FrameSet cache                     │
│  ├─ FrameSetCache (frame-level descriptor cache)              │
│  └─ HighFrequencySetProvider (high-frequency set provider, optional) │
└───────────────────────────────────────────────────────────────┘
```

### 13.2 Cache Layering Strategy

Descriptor bindings are divided into four cache lifetimes by **CacheClass**:

| Cache class | Description | Selection rule | Lifetime |
|--------|------|----------|----------|
| `MATERIAL` | Set containing SAMPLED_IMAGE | A texture sampler binding exists | Per-frame isolated, reused for the same material within a frame |
| `PER_FRAME` | Set containing dynamic UBO / SSBO | A dynamic/ubo/per-draw binding exists | Reset every frame |
| `PER_DRAW` | Set not participating in caching | Enum bit retained; currently `chooseCacheClass()` only produces MATERIAL / PER_FRAME / NONE | Reallocated and written on every draw |
| `NONE` | Empty Set | No bindings | Not cached |

**Cache classification logic** (`BindingPlanBuilder.chooseCacheClass()`):
1. If the Set contains `DescriptorKind.SAMPLER` → **MATERIAL** (highest priority)
2. If the Set contains a dynamic binding or UBO / STORAGE_BUFFER / STORAGE_IMAGE → **PER_FRAME**
3. Otherwise → **NONE**

### 13.3 Binding Flow

```
DrawExecutor.execute(cmd, drawCmd, frameIndex):
  │
  ├─ obtain the Pipeline's PipelineDescriptorBindingPlan
  │   └─ cached by VkReflectionManager, built by BindingPlanBuilder
  │
  ├─ DescriptorSetBinder.bindForDraw(DescriptorBindRequest)
  │   │
  │   ├─ iterate over each SetBindingPlan in the plan
  │   │
  │   ├─ PlanDrivenSetResolver.resolveAndWriteSet():
  │   │   ├─ CacheClass.MATERIAL ?
  │   │   │   └─ look up the per-frame isolated materialCache[frameIndex]
  │   │   │       ├─ hit (MaterialSetKey) → return directly
  │   │   │       └─ miss → alloc + write → cache
  │   │   ├─ CacheClass.PER_FRAME ?
  │   │   │   └─ look up the per-frame isolated frameCache[frameIndex]
  │   │   │       ├─ hit (FrameSetKey) → return directly
  │   │   │       └─ miss → alloc + write → cache
  │   │   └─ CacheClass.PER_DRAW / NONE ?
  │   │       └─ allocDescriptorSet + write (not cached)
  │   │
  │   └─ build DescriptorBindResult (sparse Set indices + dynamic offsets)
  │
  ├─ SparseSetBinder.bindSparseDescriptorSets()
  │   └─ split into windows of consecutive Set numbers then call vkCmdBindDescriptorSets
  ├─ vkCmdPushConstants(cmd, pushConstantData)
  └─ vkCmdDraw / vkCmdDrawIndexed
```

### 13.4 Plan-Driven Set Resolution (PlanDrivenSetResolver)

`PlanDrivenSetResolver` is the core executor of descriptor binding, responsible for resolving and writing descriptor sets according to the binding plan:

**Per-frame isolated cache design**:
```
PlanDrivenSetResolver
  ├─ materialCacheByFrame: Map<Integer, Map<MaterialSetKey, Long>>
  │   └─ an independent material cache Map per frame slot
  └─ frameCache: Map<Integer, Map<FrameSetKey, Long>>
      └─ an independent frame-level cache Map per frame slot
```

**At frame start (beginFrame)**:
1. forcibly clear the current frame's old handles (the underlying Pool was just reset, so old handles become dangling pointers)
2. clean up historical redundant keys (keep the current frame and the previous frame to prevent memory leaks)

**MaterialSetKey** contains: `setLayout + pipelineHash + views[] + samplers[]`
**FrameSetKey** contains: `frameIndex + setLayout + pipelineHash + objectId + extraTexId`

**Write operations are dispatched by descriptor type**:

| Descriptor type | Handling method | Data source |
|-----------|----------|----------|
| `SAMPLER` (COMBINED_IMAGE_SAMPLER) | `writeSamplerBinding()` | pickTexture() + getOrCreateVkTexture |
| `UNIFORM_BUFFER` (dynamic) | `writeBufferBinding()` | perDrawUboHandle + UboLayout offset/range |
| `STORAGE_BUFFER` | `writeStorageBufferBinding()` | drawCmd.ssbos[binding] or computeCmd.ssbos |
| `STORAGE_IMAGE` | `writeStorageImageBinding()` | drawCmd.images[binding] or computeCmd.images |

### 13.5 Texture Selection Strategy (pickTexture)

`PlanDrivenSetResolver.pickTexture()` selects textures by priority:

1. **Custom texture slots** (`DrawCmd.customImageSlots[]` + `customImageTextures[]`): iterate over at most 32 custom bindings,
   matching (set, binding). **A hit on a slot wins**: even if the texture is `null` it does not fall back to tex0,
   otherwise missing NormalMap/SpecularMap etc. would be incorrectly bound to the diffuse texture
2. **Main color map** (`DrawCmd.jmeTex0Snapshot`): if the whiteTex0 fallback is not in use, return tex0

Sampler handles preferentially reuse `DrawCmd.tex0/light/extraSamplerSnapshot` (avoiding a new
`VkSamplerKey` lookup per draw); the rest go through `runtime.getOrCreateSampler()`.

### 13.6 Sparse Descriptor Set Binding (SparseSetBinder)

`SparseSetBinder` handles non-consecutive descriptor set binding in Vulkan:

```
SparseSetBinder.bindSparseDescriptorSets():
  ├─ if there is no setIndices (consecutive binding) → a single vkCmdBindDescriptorSets
  └─ if setIndices is present (sparse binding):
      ├─ split into multiple windows by consecutive set numbers
      │   e.g. sets [0,1,3,4] → win0:[0,1], win1:[3,4]
      ├─ allocate dynamic offsets window by window
      └─ call vkCmdBindDescriptorSets window by window
```

### 13.7 Frame-Level Descriptor Pool (VulkanFrameDescriptors)

At the start of every frame, the `VulkanFrameDescriptors` of the corresponding frame slot executes `beginFrame()`:
- resets the DescriptorPool (`vkResetDescriptorPool`), releasing all DescriptorSets allocated in the previous frame
- retains the most recent 16 pools (`MAX_POOL_RETAIN_COUNT`), destroying older pools beyond that count
- automatically creates a new pool when the pool capacity is insufficient (capacity doubling strategy)

**Descriptor pool type configuration**:

| Descriptor type | Count formula | Description |
|-----------|---------|------|
| `UNIFORM_BUFFER_DYNAMIC` | `max(maxSets*4, 4096)` | Dynamic UBO |
| `COMBINED_IMAGE_SAMPLER` | `max(maxCombinedImageSamplers, maxSets*8)` | Texture sampler |
| `STORAGE_BUFFER` | `max(maxSets, 512)` | Storage buffer (SSBO) |
| `STORAGE_IMAGE` | `max(maxSets, 512)` | Storage image |
| `STORAGE_BUFFER_DYNAMIC` | `max(maxSets*4, 4096)` | Instance SSBO for autoInstance (§37) |

### 13.8 Descriptor Type Classification (DescriptorKind)

`BindingPlanEntry.DescriptorKind.of(descriptorType)` parses the descriptor type string into an
enum exactly once at the **reflection stage**; at draw time everything is an integer/enum comparison:

| `DescriptorKind` | Decision rule | Typical scenario |
|------|----------|----------|
| `UNIFORM_BUFFER` | type contains `UNIFORM_BUFFER` | per-draw UBO / application UBO |
| `SAMPLER` | type contains `COMBINED_IMAGE_SAMPLER` / `SAMPLED_IMAGE` / `SEPARATE_IMAGE` | all texture samplers |
| `STORAGE_BUFFER` | type contains `STORAGE_BUFFER` | SSBO |
| `STORAGE_IMAGE` | type contains `STORAGE_IMAGE` | Compute/storage image |
| `OTHER` | others | Reserved |

`BindingPlanEntry.kind` and `SetBindingPlan.samplerBindings|uniformBufferBindings|hasDynamic`
are the only classification basis at draw time; there is no longer a `ResourceSemantic` string classification (removed).

### 13.9 Cache Classification (CacheClass)

See [§13.2 Cache Layering Strategy](#132-cache-layering-strategy); it is not repeated here.

### 13.10 BindingPlanBuilder

`BindingPlanBuilder` builds two binding plans from `VkReflectionResult`:

**1. ParamBindingPlan**: used by the frontend to quickly locate texture/UBO slots
```
buildParamBindingPlan(rr):
  ├─ iterate over descriptorBindings:
  │   ├─ COMBINED_IMAGE_SAMPLER → setTextureSlot() + samplerByName
  │   └─ UNIFORM_BUFFER → setUboSlot()
  └─ record the slot with the smallest binding index per set
```

**2. PipelineDescriptorBindingPlan**: the detailed plan used for descriptor set binding
```
buildPipelineBindingPlan(rr):
  ├─ group BindingPlanEntry by set (descriptorType string → DescriptorKind parsed once)
  ├─ sort by binding in ascending order
  ├─ determine the CacheClass for each set
  └─ collect all dynamic bindings → dynamicOrder
```

### 13.11 Performance Optimization: Dynamic Offsets

For UBO data updated per object (such as the WVP matrix), the system does not create an independent `VkDescriptorSet` for each object, but uses `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC`.
- **Principle**: pass a `pDynamicOffsets` array when calling `vkCmdBindDescriptorSets`.
- **Advantage**: the descriptor set is bound once at material or frame level, after which switching an object's Uniform data only requires changing a single 64-bit offset.
- **Complexity**: reduces update complexity from $O(\text{ObjectCount})$ to $O(1)$ (just one binding + offset passing).

### 13.12 Binding Request and Result

**DescriptorBindRequest** (pooled request object):
```java
// descriptor binding request for a single draw
pipeline, drawCmd/computeCmd, frameIndex,
perDrawUboHandle/range, dynamicOffset,
objectId, extraTexId, pipelineHash
```

**DescriptorBindResult** (binding result):
```java
// supports sparse binding (non-consecutive Set indices)
sets[], setIndices[], dynamicOffsets[], dynamicOffsetSetIndices[], firstSet
```

---

## 14. UBO System and Uniform Data Transfer

### 14.1 Architecture Overview

The Vulkan backend uses a **Per-Draw dynamic UBO** approach to pass Uniform data, replacing OpenGL's `glUniform` calls.
This approach uses **VMA persistent mapping** memory to achieve zero-latency CPU writes, and offsets dynamically at bind time via `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC` combined with `dynamicOffset`, reducing the descriptor update overhead from $O(\text{ObjectCount})$ to $O(1)$.

```
VulkanDescriptors (Per-Draw UBO manager)
  ├─ ubo: VkBuffer                  ← large persistently mapped UBO buffer
  ├─ uboMappedPointer: long         ← VMA persistent mapping pointer (avoids repeated map/unmap)
  ├─ headBytes[]: int               ← allocation cursor per frame slot
  │
  ├─ init(whiteTex)                 ← create the UBO and map it persistently
  ├─ beginFrame(frameIndex)         ← reset the allocation cursor
  ├─ allocPerDraw(frameIndex, size) ← allocate the UBO slice for one draw
  ├─ writePerDraw(frameIndex, offset, data, ...) ← write Uniform data
  └─ destroy()                      ← unmap and destroy
```

### 14.2 VkUboLayout (UBO Memory Layout Blueprint)

`VkUboLayout` acts as a "translation dictionary", recording the exact position and size of each Uniform variable from the Shader within the UBO memory block:

```
VkUboLayout
  ├─ fields: UboField[]             ← metadata of all Uniform variables
  │   ├─ name: String               ← variable name (e.g. "g_WorldViewProjectionMatrix")
  │   ├─ offset: int                ← byte offset
  │   └─ size: int                  ← byte size
  ├─ sliceSize: int                 ← total size of the aligned UBO slice
  ├─ offResolution: int             ← offset of "g_Resolution" (O(1) fast access)
  └─ offTime: int                   ← offset of "g_Time" (O(1) fast access)
```

**Creation flow**:
```
SPIR-V reflection result (VkReflectionResult)
  └─ VkUboLayout.fromReflection(rr)
      ├─ iterate over rr.uboMembers → record name/offset/size of each variable
      ├─ cache high-frequency variable offsets (g_Resolution, g_Time)
      ├─ compute the maximum memory bound → align up to 256 bytes
      └─ if there is no WVP matrix → the slice is still aligned to 256 bytes (an empty layout is returned when reflection is unavailable, §14.5)
```

### 14.2b VkPushConstantLayout (per-object push constant layout)

`VulkanShaderNormalizer` moves jME's per-object uniforms (`g_WorldViewProjectionMatrix`,
`g_WorldMatrix`, `g_NormalMatrix` and so on, which must actually be referenced by the shader) out of the merged UBO into
`layout(push_constant) uniform VkPerObject { ... };`; `VkPushConstantLayout` records the member offsets and
total size of that block (also from `rr.pushConstantMembers` reflection, see `SpirvStageParser`).

Effect: the UBO keeps only per-frame/per-material constants, so consecutive draws of the same material can reuse the same UBO slice and the same
descriptor set binding, and each draw only needs `vkCmdPushConstants` + `vkCmdDrawIndexed`.
When the whole per-object data set exceeds the device's `maxPushConstantsSize` (or contains arrays), it automatically falls back to the UBO path.

This path is enabled by `-Djme3.vulkan.pushConstants=true` and **is off by default**: in measurements (RTX 3070 Ti,
1000 draws) enabling it made the frame time slightly worse (2.63 ms vs 2.55 ms) — because UBO packing still writes every field in full,
while push constants merely add one more packing step + `vkCmdPushConstants`; default enablement should be re-evaluated after per-object fields and static fields are truly
stored separately.
When enabled, the shader cache key carries the push constant budget, so toggling the flag does not hit stale cache entries.

### 14.2c Per-Draw Fast Paths (Descriptor Binding / UBO Packing)

In the draw benchmark of 1000 small objects of the same material, the bulk of CPU-side submission cost was "rebuilding the descriptor binding result per draw"
and "repacking the entire union UBO per draw". Both places now have a "skip if the state is unchanged" fast path:

- `DefaultDescriptorSetBinder.bindForDraw`: when the pipeline key is the same within a frame, the material inputs
  (`jmeTex0Snapshot` / `jmeLightSnapshot` / `jmeExtraSnapshot` + `customImageTextures`)
  are the same, and there is no application-level UBO/SSBO/storage image, it directly reuses the previously resolved
  `DescriptorBindResult` and only overwrites the per-draw dynamic offset, skipping
  `MaterialSetKey` construction (string uppercasing + HashMap lookup).
  A new `DescriptorBindResult` is only created when a real re-resolution happens; on a fast-path hit the object identity stays the same,
  and `DrawExecutor` uses that to skip the redundant `vkCmdBindDescriptorSets`.
- `BindingPlanEntry.kind` and `SetBindingPlan.samplerBindings|uniformBufferBindings|hasDynamic`:
  the descriptorType string is parsed only once during reflection, and everything at draw time is an integer comparison.
- `DrawCmdBuilder.packUboForDraw` + `UboPackPlan`: field → `Uniform` reference,
  the field's offset within the `float[]`, and the write strategy (mat4/mat3/vec4/color/vec3/vec2/float/int/bool)
  are all precomputed per (layout, shader), so at draw time only "fetch the value + expand and write floats via switch" is done,
  instead of going through the instanceof chain of `UboDataPacker.writeUboField` for every field (that method is 725 bytes,
  and will not be inlined). `-Djme3.vulkan.disableFastUboPack=true` falls back to the old path for A/B testing.

Measured (RTX 3070 Ti, 1280x720, vsync off, draw mode 1000 boxes, 1500 frames of stats):
median frame time **2.22-2.26 ms → 1.60-1.70 ms** (about -30%). In JFR,
`DefaultDescriptorSetBinder` 0.375 → 0.018 ms/frame, `FrameRecorder` 0.69 → 0.09 ms/frame,
`DrawExecutor.executeList` 0.62 → 0.06 ms/frame. After that, three more per-draw table lookups were removed: the binder directly uses
the `DrawCmd.bindingPlan` cached at build time (no more HashMap lookup), `VkPipelineKey.activeTypes()`
caches its result (previously `DrawExecutor.drawMesh` allocated an `int[]` per draw), and `DrawExecutor` reuses
a single `DescriptorBindRequest` (no more `synchronized` object pool).
GPU time is unchanged (~0.1 ms); almost all of the backend's remaining self time is `packUboForDraw` (~0.13 ms/frame),
and the rest of the bulk is in the jME frontend (`Material.render`) and geometry sorting (`ListSort`).

### 14.2d union UBO Keeps Only Referenced Members

After merging the uniforms of two stages, `VulkanShaderNormalizer` uses `isReferenced` (word-boundary matching,
the same criterion as push constant partitioning) to strip **declared but unreferenced** members from the union UBO:
glslang does not trim unused global uniforms, and `Common/ShaderLib/*.glsl` declares
`g_WorldMatrix` / `g_NormalMatrix` etc. for every optional feature. When a whole block would be trimmed empty it is kept as is (GLSL does not allow empty blocks, and
the per-draw UBO binding/slice chain depends on the block existing).

Measured (`-Djme3.vulkan.dumpUboLayout=true` prints the members of each pipeline):

| Material | Before trim | After trim | per-draw slice |
|------|--------|--------|---------------|
| `Unshaded.j3md` | 10 members | **3** (`g_WorldViewProjectionMatrix` / `m_Color` / `m_PointSize`) | 512 B → **256 B** |
| `Lighting.j3md` | 16 members | 10 | 512 B |

On the 1000-draw baseline, `packUboForDraw` drops from 0.283 ms/frame to 0.205 ms/frame, and the median frame time goes
1.80 → 1.70 ms. The remaining ~0.2 ms is no longer a question of "how many fields are written", but the access locality of the
`float[1024]` that every `DrawCmd` carries (1000 arrays of 4 KB scattered across 4 MB of memory, of which only 256 B is written per frame) —
the next step should be to change the per-draw UBO into **one contiguous arena per frame** (or simply write directly into the mapped ring buffer).

After changing the adapter / normalization logic you must also bump `SCHEMA_VERSION` for both `ShaderAdapterDiskCache` and `SpirvDiskCache`
(currently **5**), otherwise stale adaptation results will be hit; deleting
`%LOCALAPPDATA%\jme3-vulkan\adapter\adapter-v5-*` also forces a rebuild.

### 14.3 Per-Draw UBO Memory Layout

```
┌──────────────────────────────────────────────────────────────┐
│              VulkanDescriptors UBO buffer                    │
│                                                              │
│  Frame 0                          Frame 1                    │
│  ┌──────────┬──────────┬─────┐   ┌──────────┬──────────┬───┐│
│  │ Draw 0   │ Draw 1   │ ... │   │ Draw 0   │ Draw 1   │...││
│  │ (256B)   │ (256B)   │     │   │ (256B)   │ (256B)   │   ││
│  └──────────┴──────────┴─────┘   └──────────┴──────────┴───┘│
│  ↑ headBytes[0]=0               ↑ headBytes[1]=0            │
│                                                              │
│  Each slice contains:                                        │
│  ├─ g_WorldViewProjectionMatrix (64B, offset=0)              │
│  ├─ m_Color (16B)                                            │
│  ├─ g_Resolution (16B) ← auto-filled with framebuffer size   │
│  ├─ g_Time (16B)       ← jME Time world parameter (fallback: elapsed time) │
│  └─ other custom Uniform variables                           │
└──────────────────────────────────────────────────────────────┘
```

### 14.3b Semantics of `g_Time` / `g_Resolution`

- `g_Time` is exactly jME's world parameter `Time`: `Material.render()` →
  `RenderManager.updateUniformBindings()` → `UniformBindingManager.newFrame()`,
  and the value is `Timer.getTimeInSeconds()` (**counted from application start**).
  `DrawCmdBuilder.packUboForDraw()` already writes it into `uboData`; when `DrawCmd.timeFromJme`
  is `true`, `VulkanDescriptors.writePerDraw()` **no longer overwrites** it, so it comes from exactly the same source as the GL backend.
- It only falls back when the material does not write `Time` into `WorldParameters` (`g_Time` has no
  `UniformBinding.Time`): the value then comes from `VulkanRuntime.getElapsedSeconds()`
  (elapsed seconds counted from backend init); the push-constant form of Time uses the same source.
- **Do not use `System.nanoTime()*1e-9` as `g_Time` again**: that is "uptime since boot" (measured up to
  2.4e5 s), where float32 precision is only 0.015 s or coarser. When a procedural shader uses it as a noise coordinate,
  once the coordinate exceeds 2^24, `n` and `n+1` round to the same float and interpolation/detail collapses entirely —
  that is exactly why the RTS main menu's `Shaders/StarrySky` fades out, its star points become blunt, and its appearance drifts with uptime.

### 14.4 Key Parameters

| Parameter | Value | Description |
|------|-----|------|
| `PER_FRAME_MAX_DRAWS` | 8192 | Maximum draw count per frame (when exceeded, `allocPerDraw` throws UBO overflow and it enters `[stats] dropped:`) |
| `DEFAULT_PER_DRAW_ALIGNMENT` | 256 | UBO slice alignment (minUniformBufferOffsetAlignment) |
| `DEFAULT_PER_DRAW_SLICE_SIZE` | 4096 | Default slice size |

**Runtime adjustment**:
- `setPerDrawAlignment(alignment)`: dynamically adjusts the alignment according to the device's `minUniformBufferOffsetAlignment`
- `ensurePerDrawSliceSizeAtLeast(requiredSliceSize)`: automatically grows the slice when reflection finds a UBO layout larger than the default size
- Total UBO buffer size = `framesInFlight * PER_FRAME_MAX_DRAWS * perDrawSliceSize`
- `allocPerDraw(frameIndex, size)` returns an **absolute address** including the frame base offset, for direct mapped writes through VMA

### 14.5 Fallback Layout (empty)

The earlier hard-coded `fixedStage1` layout has been removed. Now, when reflection is unavailable (or
`s.forceFixedUboLayout = true`), `VulkanRuntimeFacade.getPipelineUboLayout()`
returns `VkUboLayout.empty()`:

- `fields` is empty, `offResolution/offTime = -1`
- `sliceSize` is still aligned to 256 bytes, guaranteeing valid per-draw slices and dynamic offsets
- UBO writes become no-ops; no per-object data is pushed at all

This path is only used for diagnostics (forced fixed layout / pipeline manager not yet initialized); normal rendering always goes through
`VkUboLayout.fromReflection()`.

---

## 15. Resource Management System

### 15.1 Resource Manager Overview

| Manager | Responsibility | Cache key |
|--------|------|--------|
| `VulkanMeshManager` | Mesh VBO/IBO management | `IdentityHashMap<Mesh, VkMeshGpu>` |
| `VulkanTextureManager` | Texture Image/ImageView management | `WeakHashMap<Texture, VkTexture>` |
| `VulkanSamplerManager` | Sampler management | VkSamplerKey |
| `VulkanPipelineManager` | Pipeline cache | VkPipelineKey / VkComputePipelineKey |
| `VulkanFrameBufferManager` | Framebuffer management | FrameBuffer ID (including layer/level variants) |
| `VulkanRenderTargetManager` | Render target management | Swapchain + offscreen targets |
| `VulkanMaterialManager` | Material descriptor management | VkMaterialKey + setLayout |
| `VulkanMaterialDescriptors` | Material-level descriptor sets | Material hash (pooled) |
| `VulkanBufferObjectManager` | SSBO management | `IdentityHashMap<BufferObject, VkBuffer>` |

### 15.2 Resource Factory (VkResourceFactory)

`VkResourceFactory` is the unified entry point for creating low-level Vulkan resources:

| Method | Description |
|------|------|
| `createBuffer(size, usage, properties)` | Create VkBuffer + VMA allocation (including the persistently mapped pointer) |
| `createImageView(image, format, aspect)` | Create VkImageView |
| `createDepth(w, h, depthFormat)` | Create a depth buffer resource |
| `createTexture2DFromBuffer(pixels, w, h, vkFormat)` | Create a texture from CPU data (Staging → GPU) |
| `createTextureFromSlices(slices, w, h, depth, ...)` | 2D array / cube / 3D per-layer upload |
| `uploadTextureData(tex, slices, w, h, ...)` | In-place re-upload (dynamic textures, §15.7) |
| `modifyTexture(tex, data, w, h, x, y)` | Sub-region update (`Renderer.modifyTexture`) |
| `createEmptyTexture(w, h, depth, vkFormat, viewType)` | Empty texture (RTT/storage image) |
| `createDepthTexture` / `createMultisampleColor` / `createMultisampleDepth` | Internal attachments |
| `create1x1Rgba8Texture(r, g, b, a)` | 1x1 solid-color placeholder texture |
| `getAttachmentView(tex, mip, layer)` | Single-layer 2D attachment view of a cube face / array slice |
| `copyBuffer(src, dst, size)` | Buffer copy |
| `downloadImagePixels(...)` | GPU → CPU pixel readback |
| `beginTransferBatch()` / `endTransferBatch()` | Batched transfer optimization |

**Batched transfer mechanism**:
```
beginTransferBatch()
  ├─ Create a single-submit command buffer
  ├─ Multiple createTexture2DFromBuffer() calls → share the same command buffer
  └─ endTransferBatch() → one-time submit + wait for completion + clean up staging buffers
```

### 15.3 VkBuffer Data Structure

```java
public final class VkBuffer {
    public long handle;          // VkBuffer handle
    public long memory;          // VMA Allocation handle
    public long capacity;        // Buffer capacity (bytes)
    public boolean isHostVisible; // Whether host visible
    public long mappedPointer;   // VMA persistent mapped pointer (avoids repeated map/unmap)
    public boolean isHostCoherent; // HOST_COHERENT: CPU writes need no extra flush
}
```

> For non-coherent host-visible memory, `vmaFlushAllocation` is called per dirty range after
> `memCopy` (handled uniformly by `VkResourceFactory.writeToMemory`).

### 15.4 Mesh Resources (VkMeshGpu)

```
jME3 Mesh
  └─ VertexBuffer[] (Position, Normal, TexCoord, Color, ...)
      │
      ├─ Each VertexBuffer → independent VkBuffer (VMA allocation)
      │   ├─ usage: VERTEX_BUFFER | TRANSFER_DST
      │   └─ memoryProperty: DEVICE_LOCAL (static) or HOST_VISIBLE (dynamic)
      │
      └─ IndexBuffer (if any) → VkBuffer
          ├─ usage: INDEX_BUFFER | TRANSFER_DST
          └─ Supports 16-bit/32-bit indices
```

### 15.5 VulkanMeshManager Detailed Implementation

`VulkanMeshManager` manages the Mesh → VkMeshGpu mapping, supporting efficient caching and dynamic updates:

```
VulkanMeshManager
  ├─ cache: IdentityHashMap<Mesh, VkMeshGpu>   ← cache based on object identity
  ├─ reverseIndex: Map<VertexBuffer, Set<Mesh>> ← reverse index (for efficient invalidation)
  ├─ rf: VkResourceFactory                      ← resource factory
  ├─ deferredReleaseQueue                        ← deferred release queue
  └─ currentFrameSlotSupplier                    ← current frame slot supplier
```

**Caching strategy**:
- Uses `IdentityHashMap` instead of `HashMap` to avoid the overhead of `Mesh.equals()`
- The reverse index `VertexBuffer → Set<Mesh>` supports quickly locating and invalidating all associated Meshes through a single VertexBuffer

**Dynamic/static memory strategy**:

| Buffer type | Memory strategy | Description |
|----------|----------|------|
| Static (Static) | `DEVICE_LOCAL` + Staging copy | GPU-exclusive VRAM, uploaded via a staging buffer |
| Dynamic (Dynamic/Stream) | `HOST_VISIBLE` + persistent mapping | CPU can write directly, no Staging needed |
| Static but updated | First update upgrades to a `HOST_VISIBLE` ring slot | Avoids rebuilding the whole mesh on every update |

**Dynamic buffer ring slots (replacing orphaning)**:
```
updateBufferDataFast / reuploadReplacedVertexBuffers / refreshIndex
  ├─ Maintain VkBuffer[MAX_FRAMES_IN_FLIGHT + 1] per (mesh, attribute)
  ├─ Write to ring[frameIndex % slots] (write directly to the persistent mapped pointer)
  └─ gpu.vbos / gpu.ibo point to the current slot; old slots stay valid until reused
```
The slot count is one more than the number of frames in flight, ensuring that a slot still referenced by the previous frame's command buffer is not overwritten early. In steady state each update is a single
`memCopy`, with no more VMA allocation/free; only size growth, attribute removal, or an incompatible layout triggers a rebuild or a
downgrade to a full mesh rebuild. Device-local buffers with `Static` usage are upgraded to host-visible
ring slots on their first update — otherwise "`updateData` every frame" would keep falling back to destroy + rebuild (RTS's `MeshTrail` once suffered
about 120 VMA creations per frame because of this; a 200-unit scene dropped from 21.6 ms to 14.1 ms).

**Batched asynchronous transfer**:
```
getOrCreate(mesh)
  ├─ rf.beginTransferBatch()     ← start batched transfer
  ├─ Create a VBO for each VertexBuffer
  ├─ Create the IBO (if any)
  └─ rf.endTransferBatch()       ← submit all transfer commands at once
```

**Synchronization before each draw (`refresh`)**:

jME has two kinds of "data changed" paths, and the backend must cover both:

1. The same `VertexBuffer` object is `updateData(...)`d: only `isUpdateNeeded()` is set,
   and `updateBufferDataFast` writes into the current frame's ring slot.
2. The whole buffer is replaced: `Mesh.clearBuffer(type)` + `Mesh.setBuffer(type, ...)`
   creates a **new** `VertexBuffer`; the old buffer's `updateNeeded` has nothing to do with it,
   and the reverse index `vbToMeshes` doesn't know about it either. `TerrainPatch`'s LOD
   (`UpdatedTerrainPatch.updateAll()`) is exactly this path.

`MeshBufferState` handles the pure CPU comparison for the second kind (attribute/interleaved block identity, index data length), and its
`decideRefreshAction(mesh, gpu)` returns a four-state decision. **Attribute mismatch taking precedence over the index-change check is a deliberate order**
(inherited from the pre-C6 inline short-circuit, see that method's javadoc): when both attributes and indices are replaced in the same frame it returns REUPLOAD_VBOS,
and the execution layer supplements the IBO after a successful reupload. `VulkanMeshManager.refresh(mesh)` runs before every draw in
`VKRenderer.renderMesh`:

```
refresh(mesh)
  ├─ Step 1: current VertexBuffer has isUpdateNeeded() → write the ring slot (downgrade to a full rebuild when in-place update is impossible)
  └─ Step 2: decideRefreshAction four-state decision
        REUSE          → no change, reuse the original VkMeshGpu directly
        REFRESH_INDEX  → write the IBO ring slot (indexCount / indexType synchronized)
        REUPLOAD_VBOS  → write ring slots per attribute; if the index was also replaced in the same frame, supplement the IBO after a successful reupload
        FULL_REBUILD   → incompatible layout / interleaved block identity changed → destroy + getOrCreate rebuild
```

Since C6, `refresh` returns a still-valid `VkMeshGpu` (it returns null in three cases: no cache entry / step 1 downgrade / FULL_REBUILD),
and `VKRenderer.renderMesh` passes it straight to `DrawCmdBuilder.build(...)`'s
6-arg overload for direct reuse, saving the second MeshKey + HashMap lookup per draw.

`VulkanMeshManager.indexUploadCount()` is a diagnostic counter used by `VulkanTerrainTest` /
`VulkanUpdateBufferDataTest` (the same-frame double-swap evidence chain):
if the index was replaced but the counter didn't move, the demo fails directly with a non-zero exit code.

`[stats] meshUpload: vboCreate=…, vboDestroy=…, bytes=…, indexUploads=…, fullRebuild=…,
bufferWrites=…` are diagnostic counters for the upload path: in steady state `vboCreate` should not grow with the frame count,
and `fullRebuild` should be 0.

### 15.6 Texture Resources (VkTexture)

```
jME3 Texture
  └─ Image (pixel data)
      │
      ├─ VkImage (VMA allocation)
      │   ├─ format: mapped from Image.Format
      │   ├─ usage: SAMPLED | TRANSFER_DST | TRANSFER_SRC | STORAGE | COLOR_ATTACHMENT (empty render target)
      │   └─ tiling: LINEAR or OPTIMAL
      │
      ├─ VkImageView
      │   └─ type: 2D / CUBE / 2D_ARRAY / 3D
      │
      ├─ attachmentViews: Map<(mip, layer), VkImageView>
      │   └─ single-layer 2D attachment view of a cube face / array slice, destroyed with the texture
      │
      └─ Staging Buffer (CPU → GPU transfer)
          ├─ usage: TRANSFER_SRC
          └─ memoryProperty: HOST_VISIBLE | HOST_COHERENT
```

**Empty render target textures**: textures with `Image.getData(0) == null` (`new Texture2D/TextureCubeMap/
TextureArray(...)` and then attached directly to a `FrameBuffer`) create a real VkImage instead of falling back to the white texture.
`TextureCubeMap` forces 6 layers and carries `VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT`;
`VkTextureFactory.getAttachmentView(tex, mip, layer)` creates (and caches) a single-layer `2D` view for each cube face/array slice — a whole
`CUBE`/`2D_ARRAY` view cannot be used as a color attachment.

### 15.7 VulkanTextureManager Detailed Implementation

`VulkanTextureManager` manages the Texture → VkTexture mapping, supporting format conversion and sRGB control:

```
VulkanTextureManager
  ├─ cache: WeakHashMap<Texture, VkTexture>   ← weak-reference cache (allows GC)
  ├─ whiteTex: VkTexture                      ← white placeholder texture
  ├─ rf: VkResourceFactory
  ├─ deferredReleaseQueue
  ├─ currentFrameSlotSupplier
  └─ linearizeSrgbSupplier: BooleanSupplier   ← sRGB linearization switch
```

**Format conversion** (all go through `VkFormats`, see §33.3):

| jME3 format | Conversion operation | Vulkan format |
|-----------|----------|-------------|
| `RGBA8` | Used directly | `R8G8B8A8_UNORM` (`_SRGB` when sRGB) |
| `ABGR8` / `ARGB8` / `BGR8` / `RGB8` | Channel reorder/pad to RGBA8 | `R8G8B8A8_UNORM` |
| `BGRA8` | Used directly | `B8G8R8A8_UNORM` |
| `Luminance8` | Single channel | `R8_UNORM` |
| `Luminance8Alpha8` | Two channels | `R8G8_UNORM` |
| `RGBA16F` | Used directly | `R16G16B16A16_SFLOAT` |
| `RGBA32F` | Used directly | `R32G32B32A32_SFLOAT` |
| `Depth24` | Has stencil bits | `D24_UNORM_S8_UINT` |
| `Depth32F` | No stencil | `D32_SFLOAT` |

**sRGB detection**:
- When `linearizeSrgbImages = true`, RGB8/RGBA8 textures use the `_SRGB` format variant
- Switched dynamically at runtime via `VulkanRuntime.setLinearizeSrgbImages()`
- On switching, all cached textures are automatically destroyed, forcing a re-upload with the new format

**Invalidation mechanisms**:
- `invalidate(Texture)` → removes from the cache and registers it in the deferred release queue
- `invalidateByImage(Image)` → reverse-looks up and invalidates associated textures through the Image object

**Dynamic updates (jME's `Image.setUpdateNeeded()` / `Texture.setImage(...)`)**:

After a cache hit, `getOrCreate` no longer returns directly, but first makes a refresh decision
(`VkTexture.sourceImage` records the `Image` instance used when the texture was built):

| Case | Handling |
|------|------|
| Same `Image`, unchanged size/VkFormat/view type, `isUpdateNeeded()` | In-place re-upload: `VkResourceFactory.uploadTextureData` overwrites the existing VkImage with a staging buffer (`*_OPTIMAL → TRANSFER_DST → SHADER_READ_ONLY`), **without** rebuilding the view/sampler, so descriptor sets and `VkMaterialKey` keep hitting |
| `Texture.setImage(newImage)` (`sourceImage != img`) or a change in size/format/mip chain | The old texture goes into the deferred release queue, and normal creation runs for the new Image |
| `Image.getData(0) == null` (RTT/offscreen target) | No re-upload, to avoid overwriting GPU render results with empty data |

After a successful upload, `Image.clearUpdateNeeded()` is called, consistent with the semantics of the GL backend's `updateTexImageData`.
Dynamic fonts (`ttfdecoder` baking glyph pages on demand) and animated textures both rely on this path;
`VulkanDynamicTextureTest` (`gpuSmoke`) changes pixels every frame, swaps the Image every 8 frames, and reads back the offscreen center pixel for assertions.

### 15.8 VulkanBufferObjectManager (SSBO Management)

`VulkanBufferObjectManager` manages the jME3 `BufferObject` → `VkBuffer` mapping, used for compute shaders and SSBOs:

```
VulkanBufferObjectManager
  ├─ cache: IdentityHashMap<BufferObject, VkBuffer>
  ├─ rf: VkResourceFactory
  ├─ deferredReleaseQueue
  └─ currentFrameSlotSupplier
```

**Memory strategy**:
- Uses `HOST_VISIBLE | HOST_COHERENT` memory, supporting zero-latency CPU writes
- Writes directly through the VMA persistent mapped pointer (`mappedPointer`), with no repeated map/unmap
- Grows automatically when data exceeds the current buffer capacity (creates a new buffer, defers the old one's release)

**Data updates**:
```
updateData(bo)
  ├─ Get or create the VkBuffer
  ├─ If mappedPointer != 0 → memCopy writes directly
  └─ Otherwise → rf.writeToMemory() writes through VMA
```

### 15.9 VMA Memory Allocation

All GPU resources are allocated through VMA (Vulkan Memory Allocator):
- Automatically manages memory block pooling
- Intelligently selects DEVICE_LOCAL / HOST_VISIBLE memory types
- Avoids VRAM fragmentation

**VMA allocation strategy**:

| Resource type | VMA Usage | Memory properties |
|----------|-----------|----------|
| Static VBO/IBO | `AUTO_PREFER_DEVICE` | `DEVICE_LOCAL` |
| Dynamic VBO | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` |
| UBO | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` (persistent mapping) |
| SSBO | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` |
| Texture (GPU) | `AUTO_PREFER_DEVICE` | `DEVICE_LOCAL` |
| Staging Buffer | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` |
| Depth buffer | `AUTO_PREFER_DEVICE` | `DEVICE_LOCAL` |

---

## 16. Material System

### 16.1 Architecture Overview

The material system maps jME3's `Material` objects to Vulkan descriptor sets:

```
VulkanMaterialManager
  ├─ Material hash → VulkanMaterialDescriptors lookup
  ├─ Texture resolution (jME3 Texture → VkTexture)
  ├─ Sampler creation (Texture → VkSampler)
  └─ Descriptor set writing and caching

VulkanMaterialDescriptors
  ├─ DescriptorPool (material-dedicated pool)
  ├─ DescriptorSetLayout
  ├─ Cache: VkMaterialKey → DescriptorSet
  └─ Auto-growth strategy
```

### 16.2 VkMaterialKey

The unique identifier of a material configuration, including the texture resolution results:

```java
public final class VkMaterialKey {
    public final long tex0View;       // main color map ImageView
    public final long tex0Sampler;    // main color map sampler
    public final long lightView;      // light map ImageView
    public final long lightSampler;   // light map sampler
}
```

### 16.3 Material Layout Key (MaterialLayoutKey)

`VulkanMaterialManager` uses `MaterialLayoutKey` as its cache key, combining the material configuration and the set layout:

```
MaterialLayoutKey = VkMaterialKey + setLayout handle
```

### 16.4 VulkanMaterialDescriptors Pool Configuration

Initial configuration of the material descriptor pool:

| Parameter | Value | Description |
|------|-----|------|
| `initialMaxSets` | 4096 | Initial maximum number of sets |
| `uniformBufferDynamic` | maxSets | Dynamic UBO descriptors |
| `combinedImageSampler` | maxSets * 2 | Texture sampler descriptors |
| Growth strategy | Doubling | Capacity doubles when the pool is full |

### 16.5 Material Cache Stats

Material cache efficiency is tracked via `VulkanRuntimeStats`:

| Counter | Description |
|--------|------|
| `materialHit` / `materialMiss` | Global material cache hits/misses |
| `materialSetAlloc` / `materialSetWrite` | Descriptor set allocation/write counts |
| `materialPoolGrow` | Material descriptor pool growth count |
| `frameMaterialHit` / `frameMaterialMiss` | Frame-level cache hits/misses |
| `frameMaterialSetWrite` | Frame-level descriptor set write count |

---

## 17. Sampler Management

### 17.1 VulkanSamplerManager

`VulkanSamplerManager` deduplicates and caches VkSamplers based on `VkSamplerKey`:

```
Texture (jME3)
  └─ Extract sampling parameters → VkSamplerKey
      ├─ magFilter / minFilter
      ├─ wrapS / wrapT / wrapR
      ├─ anisotropicFilter
      └─ lodBias
          │
          ├─ Look up the cache → return the existing VkSampler on a hit
          └─ On a miss → vkCreateSampler → store in the cache
```

### 17.2 VkSamplerKey

The unique identifier of a sampler configuration (`VkSamplerKey.java`), built from the sampling parameters of the jME3 `Texture` object:

| Field | Type | Source |
|------|------|------|
| `magFilter` | `int` | `Texture.MagFilter.ordinal()` — magnification filter |
| `minFilter` | `int` | `Texture.MinFilter.ordinal()` — minification filter |
| `wrapS` | `int` | `Texture.WrapMode.ordinal()` — S-axis wrap mode |
| `wrapT` | `int` | `Texture.WrapMode.ordinal()` — T-axis wrap mode |
| `aniso` | `int` | `Texture.getAnisotropicFilter()` or the global `defaultAniso` (the larger value) |

### 17.3 Anisotropic Filtering

At runtime the default anisotropic filtering level can be adjusted dynamically via `VulkanRuntime.setDefaultAnisotropicFilter(level)`:
- The minimum value is 1 (no anisotropic filtering)
- The maximum value is the device limit (`maxSamplerAnisotropy`)

---

## 18. Draw Command Queue and Sorting

### 18.1 DrawQueue

`DrawQueue` first collects each frame's commands in **submission order**, then splits them into `RenderPass`es by render target before recording:

```
DrawQueue
  ├─ draws: ArrayList<DrawCmd>          ← submission order (includes empty/non-renderable commands, skipped during sorting)
  ├─ computeList: ArrayList<ComputeCmd>(128)
  ├─ copyList: ArrayList<CopyCmd>(32)
  └─ passes: ArrayList<RenderPass>      ← derived by precomputeAndSort()

RenderPass (pooled, C7)
  ├─ target: FrameBuffer or null (main framebuffer)
  ├─ width/height, colorLayer/colorLevel, depthLayer/depthLevel
  ├─ clearColor/clearDepth/clearStencil + backgroundColor
  ├─ opaque: ArrayList<DrawCmd>         ← ascending by sortKey
  └─ transparent: ArrayList<DrawCmd>    ← keeps submission order
```

**Pass splitting rule**: any change in `(frameBuffer, colorLayer, colorLevel, depthLayer, depthLevel)`
starts a new `RenderPass`. Different cube faces / array slices of the same `FrameBuffer`
result in different passes (§21, §35.4).

**Opaque determination**: `depthTest && depthWrite && blendMode == Off` goes into `opaque`, otherwise into
`transparent` (no cross-pass sorting).

**Capacity limits**: `MAX_QUEUED_DRAWS = 200,000` (`draws + computeList` combined),
`MAX_QUEUED_COPIES = 64`. When exceeded they are simply dropped and the `[stats] dropped:` counter is incremented; control flow is unchanged.

### 18.2 Sorting Strategy

`DrawQueue.precomputeAndSort()` computes a `sortKey` for each DrawCmd (if not yet computed) and sorts them:

```
sortKey = (pipelineHash << 32) | materialHash
```

Sorting rules:
- Opaque objects: sorted ascending by `sortKey` within each pass (pipeline hash as primary key, material hash as secondary key)
- Transparent objects: keep the original submission order within each pass (painter's algorithm)
- Purpose: group by pipeline first, then by material, reducing pipeline switches and descriptor set switches

`MaterialBatchKey` is computed on demand during the sorting phase (`computeBatchKey`), so it carries no new
semantics beyond `sortKey`; `AutoInstanceMergeRule` reuses this key directly for merge decisions (§37).

### 18.3 DrawCmd Data Model

`DrawCmd` is a recyclable object obtained from an object pool (`POOL[65536]`) that encapsulates all the state needed for a single draw:

```
DrawCmd (pooled reuse, lock-free)
  ├─ Viewport/scissor
  │   ├─ vpX, vpY, vpW, vpH: int               ← viewport pixel rectangle
  │   ├─ clipEnabled: boolean                   ← whether clipping is enabled
  │   ├─ clipX, clipY, clipW, clipH: int        ← scissor rectangle
  │   └─ depthRangeStart, depthRangeEnd: float  ← depth range
  │
  ├─ Render target
  │   ├─ frameBuffer: FrameBuffer               ← null = main framebuffer
  │   ├─ frameBufferLayer / frameBufferLevel    ← color attachment cube face / mip
  │   ├─ frameBufferDepthLayer/DepthLevel       ← depth attachment layer/mip
  │   ├─ clearColor / clearDepth / clearStencil
  │   └─ backgroundColor: ColorRGBA
  │
  ├─ Geometry
  │   ├─ mesh: Mesh / lod / count
  │   └─ instanceData: VertexBuffer[]
  │
  ├─ Shader (five stages)
  │   ├─ vertSrc / tescSrc / teseSrc / geomSrc / fragSrc
  │   ├─ vertDefines / fragDefines (merged defines text)
  │   ├─ finalVertSrc / finalTescSrc / finalTeseSrc / finalGeomSrc / finalFragSrc
  │   ├─ vertHash / fragHash
  │   └─ shaderStages: ShaderStageSet         ← isRenderable() requires VS+FS
  │
  ├─ Texture snapshot
  │   ├─ jmeTex0Snapshot / jmeLightSnapshot / jmeExtraSnapshot
  │   ├─ tex0SamplerSnapshot / lightSamplerSnapshot / extraSamplerSnapshot: long
  │   ├─ customImageSlots[32] / customImageTextures[32] / customImageCount
  │   └─ useWhiteTex0 / useWhiteLight / useWhiteExtra
  │
  ├─ Pipeline state
  │   ├─ renderState: RenderState
  │   ├─ variant: VkVariantKey
  │   ├─ pipelineKey: VkPipelineKey / pipeline: VulkanPipeline
  │   ├─ uboLayout: VkUboLayout / bindingPlan: PipelineDescriptorBindingPlan
  │   ├─ pushConstantSize / pcFloats
  │   └─ materialBatchKey: MaterialBatchKey
  │
  ├─ Uniform data
  │   ├─ wvpSnapshot: Matrix4f / colorSnapshot: ColorRGBA
  │   ├─ uboData: float[1024] (grown on demand)
  │   ├─ uboUsedFloats / uboIsStatic / timeFromJme
  │   └─ uboDynamicOffset: int (filled in by the executor)
  │
  ├─ Resource bindings
  │   ├─ ssbos: BufferObject[16]
  │   ├─ images: TextureImage[16]
  │   └─ materialKeySnapshot / materialResolvePlan
  │
  └─ Sorting/submission
      ├─ sortKey: long
      ├─ submissionIndex: int
      ├─ objectId: int
      ├─ profileTaskId: int (-1 = not profiled)
      └─ profileBegin / profileEnd: boolean
```

**Object pool parameters**:
| Pool | Capacity |
|----|------|
| `DrawCmd.POOL` | 65536 |
| `ComputeCmd.POOL` | 256 |
| `CopyCmd.POOL` | 64 |

### 18.4 ComputeCmd Data Model

`ComputeCmd` encapsulates the state needed for compute shader dispatch and likewise uses an object pool:

```
ComputeCmd (pooled reuse)
  ├─ groupX, groupY, groupZ: int              ← number of workgroups
  ├─ shader: Shader                            ← jME3 shader reference
  ├─ compSrc, compDefines, finalCompSrc: String ← compute shader source
  ├─ compHash: int                             ← source hash
  ├─ pipelineKey: VkComputePipelineKey         ← compute pipeline cache key
  ├─ uboData: float[256]                       ← per-dispatch UBO data (1KB)
  ├─ uboDynamicOffset: int                     ← dynamic UBO offset
  ├─ ssbos: BufferObject[16]                   ← SSBO bindings
  └─ images: TextureImage[16]                  ← Storage Image bindings
```

### 18.5 CopyCmd Data Model

`CopyCmd` encapsulates framebuffer copy operations:

```
CopyCmd (pooled reuse)
  ├─ src: FrameBuffer                          ← source framebuffer
  ├─ dst: FrameBuffer                          ← destination framebuffer
  ├─ copyColor: boolean                        ← whether to copy color
  └─ copyDepth: boolean                        ← whether to copy depth
```

---

## 19. Frontend State Tracker

### 19.1 FrontendStateTracker

`FrontendStateTracker` tracks all render states set by the jME3 engine frontend, replacing OpenGL's global state machine:

```
FrontendStateTracker
  ├─ background: ColorRGBA              ← clear color
  ├─ clearColor/clearDepth/clearStencil ← clear flags
  ├─ viewport: (x, y, w, h)            ← viewport
  ├─ clipRect: (x, y, w, h)            ← scissor rectangle
  ├─ currentShader: Shader              ← current shader
  ├─ currentFb: FrameBuffer             ← current framebuffer
  ├─ mainFrameBufferOverride: FrameBuffer ← main framebuffer override (offscreen RTT)
  ├─ fbColorLayer/Level, fbDepthLayer/Level ← cube face / mip of the current attachment
  ├─ currentTextures: Texture[16]       ← texture binding array
  ├─ currentSsbos: BufferObject[16]     ← SSBO binding array
  ├─ currentUbos: BufferObject[16]      ← application UBO binding array
  ├─ currentImages: TextureImage[16]    ← storage image binding array
  ├─ renderState: RenderState           ← render state
  ├─ material: Material                 ← current material
  ├─ wvpMatrix: Matrix4f               ← world-view-projection matrix
  ├─ color: ColorRGBA                   ← current color
  ├─ depthRange: (start, end)           ← depth range
  ├─ alphaToCoverage: boolean           ← A2C toggle
  └─ stateVersion / lastSnapshotVersion ← reuse the last snapshot and texture fingerprint when unchanged
```

**Texture slot semantic constants**:

| Constant | Value | Description |
|------|-----|------|
| `UNIT_TEX0` | 0 | Main color map |
| `UNIT_LIGHT` | 1 | Light map/shadow map |
| `UNIT_EXTRA` | 2 | Extra texture (e.g. normal map) |

### 19.2 State Snapshot

On each `renderMesh()` call, `FrontendStateTracker` produces an immutable `RendererStateSnapshot`:

```java
RendererStateSnapshot snap = stateTracker.createSnapshot();
DrawCmd dc = drawCmdBuilder.build(mesh, lod, count, instanceData, snap);
```

The snapshot contains all the state information needed to build a DrawCmd, ensuring the command is self-contained.

---

## 20. Input System (SDL3)

### 20.1 Architecture

SDL3 input devices are provided by **jme3-lwjgl3** (`com.jme3.input.lwjgl`); this module is only responsible for instantiating them in
`VulkanContext` and forwarding SDL events to them:

```
VulkanContext
  ├─ SdlKeyInput        ← keyboard input (jme3-lwjgl3)
  ├─ SdlMouseInput      ← mouse input (jme3-lwjgl3)
  └─ SdlJoystickInput   ← gamepad/joystick input (jme3-lwjgl3)
```

This repository's source contains **no** classes such as `SdlKeyMap` / `SdlGameControllerDb`; the gamepad database is loaded
by jme3-lwjgl3's SDL implementation itself.

### 20.2 Event Handling Flow

```
VulkanContext.runLoop()
  └─ pollSdlEvents(dispatchToInputs)
      ├─ SDL_PollEvent() loop
      │   ├─ SDL_EVENT_QUIT → listener.requestClose(false)
      │   ├─ SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED / RESIZED / DISPLAY_CHANGED
      │   │   → updateSizes() → runtime.requestResize()
      │   └─ dispatchSdlEvent(event) → SdlKeyInput/SdlMouseInput/SdlJoystickInput
      └─ ...
```

### 20.3 Keyboard Mapping

`SdlKeyInput` (jme3-lwjgl3) is responsible for mapping SDL scancodes to jME3 `KeyInput` constants
and handles `SDL_EVENT_TEXT_INPUT`. This module only ensures that events carry the correct window ID.

### 20.4 Mouse Input (SdlMouseInput)

`SdlMouseInput` provides complete mouse input support:

| Feature | Description |
|------|------|
| Movement | `SDL_EVENT_MOUSE_MOTION` → relative/absolute coordinates |
| Buttons | `SDL_EVENT_MOUSE_BUTTON_DOWN/UP` |
| Wheel | `SDL_EVENT_MOUSE_WHEEL` |
| Cursor visibility | `SDL_ShowCursor()` |
| X11 Warp Grab | Mouse capture mode on the X11 platform |

### 20.5 Gamepad Input (SdlJoystickInput)

`SdlJoystickInput` provides gamepad support:

| Feature | Description |
|------|------|
| Hot-plug | `SDL_EVENT_GAMEPAD_ADDED/REMOVED` |
| Axis input | `SDL_EVENT_GAMEPAD_AXIS` (stick/trigger) |
| Buttons | `SDL_EVENT_GAMEPAD_BUTTON_DOWN/UP` |
| Rumble | `SDL_RumbleGamepad()` |
| Virtual gamepad | Supports virtual gamepad devices |

### 20.6 Window ID

`VulkanContext.getWindowId()` returns the SDL window ID, which input classes use to validate event ownership.

### 20.7 VulkanContext Detailed Implementation

`VulkanContext` extends `LwjglWindow` and implements `JmeContext` + `WindowHost`:

```
VulkanContext
  ├─ createContext(settings)
  │   ├─ configureSdlVulkanLoader()      ← macOS bridge, §28.3
  │   ├─ SDL_InitSubSystem(VIDEO | EVENTS)
  │   ├─ SDL_CreateWindow(VULKAN | HIDDEN | RESIZABLE | HIGH_PIXEL_DENSITY)
  │   ├─ position/fullscreen/DPI → applyFullscreenMode() + updateSizesInternal()
  │   ├─ Create SdlKeyInput / SdlMouseInput / SdlJoystickInput
  │   ├─ new VulkanRuntime(settings) + new VKRenderer(...) (or rebind)
  │   ├─ runtime.init(sdlWindow)
  │   └─ renderer.initialize() + showWindow()
  │
  ├─ runLoop()
  │   ├─ needRestart? → restartContext()
  │   ├─ pollSdlEvents(true)
  │   ├─ listener.update()
  │   ├─ runtime.renderFrame(tpf, renderer, null)
  │   ├─ renderer.postFrame()
  │   ├─ FrameLimiter.sync(targetFramerate)
  │   └─ pollSdlEvents(true)
  │
  ├─ restartContext()
  │   ├─ Reuse the same VKRenderer (only rebind the new runtime)
  │   ├─ destroyContext() + createContext() + initContextFirstTime()
  │   └─ On failure, back off 300 ms and retry once; only close the application if that also fails
  │
  └─ destroyContext()
      ├─ runtime.cleanup()
      └─ SDL_DestroyWindow()
```

**Diagnosing window creation failure**: `describeWindowCreationFailure()` attaches the SDL video driver,
the list of available drivers, and `SDL_HINT_VULKAN_LIBRARY` to the exception; when the driver is `offscreen`/`dummy` it reports
"no desktop session available / `SDL_VIDEO_DRIVER` is set" (§34.1).

> The "set the parent class's window field via reflection" and
> `SDL_SetHint(SDL_HINT_RENDER_DRIVER, "software")` mentioned in earlier documentation no longer exist.

### 20.8 VulkanSystemDelegate

`VulkanSystemDelegate` (`com.jme3.renderer.vulkan`) is jME3's system delegate implementation:

| Method | Description |
|------|------|
| `newContext(settings, type)` | Creates `VulkanContext` when Vulkan is selected; **only supports `Display`**, other types throw `UnsupportedOperationException` |
| `getPlatformAssetConfigURL()` | Returns `/com/jme3/asset/Vulkan.cfg`, falling back to the parent class when missing |
| `RENDERER_NAME` | The constant `"icyboxs.Vulkan"`, can be written to `settings.setRenderer(...)` |

Selection logic: `-Djme3.renderer=vulkan` (or `JME3_RENDERER=vulkan`) **or**
`settings.getRenderer()` equals `RENDERER_NAME`.

### 20.9 Audio

This module **does not provide** audio implementations such as `NullAudioRenderer`: `VulkanSystemDelegate` extends
`JmeDesktopSystem`, and audio is still handled by jME3 desktop system's default implementation. If an application does not need audio, it should
be disabled at the `AppSettings` / platform plugin layer, rather than relying on this backend.

---

## 21. Framebuffer and Offscreen Rendering

### 21.1 Framebuffer Management

`VulkanFrameBufferManager` manages the mapping from jME3 `FrameBuffer` objects to Vulkan resources:

```
jME3 FrameBuffer
  ├─ ColorBuffer (RenderBuffer)
  │   └─ VkTexture (Image + ImageView)
  ├─ DepthBuffer (RenderBuffer)
  │   └─ VkTexture (Image + ImageView)
  └─ samples: int (multisample count)
```

### 21.2 VulkanRenderTargetManager

`VulkanRenderTargetManager` manages the swapchain and offscreen render targets in a unified way:

```
VulkanRenderTargetManager
  ├─ swapchain: VulkanSwapchain         ← main swapchain
  ├─ offscreen: VkOffscreenTarget       ← offscreen render target
  ├─ offscreenJmeTex: Texture2D         ← jME3 texture wrapper for the offscreen target
  ├─ rf: VkResourceFactory
  ├─ vsync: boolean
  │
  ├─ init(w, h, srgb)                   ← initialize swapchain + offscreen target
  ├─ recreate(w, h, srgb)               ← recreate (on window size change)
  ├─ isOffscreenCarrier(tex)            ← test whether a texture is the offscreen carrier
  ├─ getOffscreenColorOrWhite(whiteTex) ← get the offscreen color texture or a white placeholder
  └─ cleanup()                          ← destroy all resources
```

### 21.3 Offscreen Render Target

`VkOffscreenTarget` wraps an offscreen render target:

```
VkOffscreenTarget
  ├─ color: VkTexture           ← offscreen color texture
  ├─ depth: VkDepthResources    ← offscreen depth buffer
  ├─ width / height: int        ← dimensions
  ├─ colorLayout: int           ← current layout of the color texture
  └─ depthLayout: int           ← current layout of the depth buffer
```

- Provides the offscreen color texture (`offscreenJmeTex`)
- Used by post-processing effects
- Dimensions follow the main framebuffer; recreated together with the swapchain when the window changes

### 21.4 FrameBuffer Copy

`VKRenderer.copyFrameBuffer()` generates a `CopyCmd`, executed outside the RenderPass:
- Supports separate color/depth copies
- Handles multisample resolve automatically (`vkCmdResolveImage`)
- In the non-MSAA case, uses `vkCmdBlitImage`

### 21.5 FrameBuffer Readback

`VKRenderer.readFrameBufferWithFormat()` delegates pixel readback to the Runtime:
- Default format: RGBA8
- Transfers from GPU back to CPU via a staging buffer
- Supported formats: RGB8, RGBA8, BGR8, ABGR8, Luminance8, Luminance8Alpha8
- Automatic BGRA→RGBA channel conversion
- Vertical flip (Vulkan's Y axis points down, jME3's points up)
- Reads the specified mip / cube face / array slice via
  `RenderBuffer.getLevel()/getFace()/getLayer()` (a cube face is just array layer 0..5 in Vulkan)

**Offscreen synchronization before readback**: this backend defers drawing to the end of the swapchain frame, whereas jME's
`readFrameBuffer` has synchronous semantics. `readFrameBufferWithFormat` first calls
`VulkanRuntime.flushOffscreenDraws(this)`:

```
Is the pending record queue entirely offscreen targets?
  ├─ yes → vkDeviceWaitIdle
  │        → DefaultFrameRecorder.recordOffscreenPasses() (record only passes with target != null + offscreen copy)
  │        → vkQueueSubmit + wait for fence
  │        → recycle this batch of DrawCmds (main-target draws stay queued)
  └─ no  → skip (avoid breaking draw order when the swapchain image is missing; main framebuffer readback still reads the most recently submitted frame)
```

Without this step, `EnvironmentCamera`/`LightProbeFactory` (which render 6 offscreen viewports in an AppState's `render()`
and immediately `readFrameBuffer`) would read the previous frame or even uninitialized content.
`VulkanOffscreenReadbackTest` switches the offscreen color every frame and asserts after readback; that is what locks down this ordering.

### 21.6 Color Attachment Format Validation

When generating a new `PassKey`, `VulkanRuntimeFacade.getPassKey()` uses
`vkGetPhysicalDeviceFormatProperties` (cached per format, see `VkContext`) to validate one by one whether the color/depth
attachments really support `VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT` /
`VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT`.

- **Block-compressed formats such as BC/ETC/BC7 can only be sampled, not used as render targets**. This is true in the Vulkan core spec,
  and Metal is stricter: using `MTLPixelFormatBC3_RGBA_sRGB` as a color render target directly triggers a
  `Render Pipeline Descriptor Validation` assertion and takes the process down. It now throws
  `IllegalArgumentException`, with a message containing the FBO size/sample count, attachment index, jME `Image.Format`,
  Vulkan format name, texture name/`AssetKey`, whether the render target is empty, and the current shader name.
- Only executed on a validation cache miss, so normal frames cost nothing; `DefaultFrameRecorder` also has one more
  fallback assertion before creating internal attachments (MSAA / `RenderBuffer` without `Texture`).
- `-Djme3.vulkan.passFormatCheck=warn` warns only once per FrameBuffer,
  `off` disables validation; `-Djme3.vulkan.debug.formats=true` prints
  `colorFormats/depthFormat/samples` for every new `PassKey`, to list all offscreen target formats in a scene at once.

> The right approach: use uncompressed formats for `FrameBuffer` color attachments (`RGBA8` / `RGBA16F` / `RGBA32F`),
> and use DDS/BC textures only for sampling. Vulkan has no writable block-compressed render target.

---

## 22. Fullscreen Pass

### 22.1 No Dedicated Class; Reuses the Normal Draw Flow

The backend **no longer** provides a dedicated fullscreen pass class. Every path that brings an offscreen result back to the screen goes through ordinary drawing:

- **Post-processing**: jME's `FilterPostProcessor` renders a `Filter` into a fullscreen `Quad`,
  submitted normally by `RenderManager` → `DrawCmd` → recorded by `DefaultFrameRecorder`.
  The filter's input texture is an ordinary `Texture2D`, going through the `set = 1, binding = N` sampler path.
- **Multi-pass / MRT**: `PassKey` carries the color/depth format and sample count of each attachment,
  and `DefaultFrameRecorder` begins/ends a
  `vkCmdBeginRenderingKHR` on each `setFrameBuffer` (see §21).
- **Present**: the swapchain image itself is the color attachment of the default pass, its format chosen by `VkContext`,
  consistent with the `PassKey` (see §24).

### 22.2 Why There Is No Dedicated Pass Anymore

Older versions had `VulkanFullscreenPass` (its own pipeline + fullscreen triangle + its own descriptor pool), removed in
the 3.10.0-beta3.0 refactor because:

| Cost of the old implementation | Current approach |
|---|---|
| Brought its own `VkPipelineLayout`/descriptor pool, bypassed `VkPipelineKey`, could not combine with MSAA/MRT/stencil | Goes through `VkPipelineKey`, naturally supports those combinations |
| Required separately maintaining the "offscreen texture→screen" format and sRGB handling | Shares `PassKey`/`VkFormats` with ordinary passes |
| Added yet another pipeline creation/destruction path | Only one path: `VulkanPipelineManager` |

Verification: `VulkanFilterTest` (`FilterPostProcessor` + filters such as Bloom) and
`VulkanRttTest` are both in the `gpuSmoke` list, with zero validation layer errors.

---

## 23. Compute Shader Support

### 23.1 Call Chain

```
VKRenderer.dispatchCompute(numGroupsX, numGroupsY, numGroupsZ)
  ├─ stateTracker.createSnapshot()
  ├─ drawCmdBuilder.buildCompute(groupsX, groupsY, groupsZ, snap)
  │   ├─ extract compute shader source (ShaderSourceExtractor)
  │   ├─ compute shader source hash → VkComputePipelineKey
  │   ├─ pack SSBO/Image/UBO references into ComputeCmd
  │   └─ obtain ComputeCmd from the object pool
  └─ drawQueue.enqueueCompute(ComputeCmd)

DefaultFrameRecorder.recordFrame():
  ├─ [before BeginRendering]
  └─ drawExecutor.executeComputeList(cmd, stack, frameIndex, frame, computes)
      ├─ acquire ComputePipeline (look up cache via VkComputePipelineKey)
      ├─ layout transition: storage image → VK_IMAGE_LAYOUT_GENERAL
      ├─ bind ComputePipeline (vkCmdBindPipeline)
      ├─ bind DescriptorSets (via DescriptorSetBinder)
      ├─ Push Constants (if any)
      ├─ vkCmdDispatch(cmd, x, y, z)
      └─ layout transition: storage image → VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
```

### 23.2 VkComputePipelineKey

Unique identifier of a compute pipeline, based on the compute shader source hash (single compute stage, no vertex/fragment):

```
VkComputePipelineKey
  ├─ compHash: int     ← compute shader source hash
  └─ used for Map<VkComputePipelineKey, VulkanPipeline>
```

### 23.3 Compute Pipeline Creation

Compute pipelines are created via `VulkanPipeline`'s second constructor (single compile stage):
```
VkComputePipelineCreateInfo
  ├─ stage: VK_SHADER_STAGE_COMPUTE_BIT (ShaderModule + "main")
  ├─ layout: VkPipelineLayout (with DescriptorSetLayouts + PushConstants)
  └─ vkCreateComputePipelines()
```

### 23.4 Compute Shader Reflection

`VkReflectionManager.reflectCompute(ShaderArtifact comp)` uses a separate reflection key `VkReflectionCacheKey(0, 0, compHash)`:
- Extracts STORAGE_BUFFER / STORAGE_IMAGE / UNIFORM_BUFFER bindings
- Extracts PUSH_CONSTANT size
- Calls SPIRV-Cross via `SpirvReflector.reflectCompute()`

### 23.5 SSBO/Storage Image Binding

Compute commands carry SSBO and storage image references via `ComputeCmd.ssbos[]` and `ComputeCmd.images[]`:
- `PlanDrivenSetResolver.writeStorageBufferBinding()` reads the SSBO from computeCmd and writes it into the descriptor
- `PlanDrivenSetResolver.writeStorageImageBinding()` reads the storage image from computeCmd and writes it into the descriptor

### 23.6 VulkanComputeTest

`VulkanComputeTest` verifies the complete compute shader flow: shader compilation → pipeline creation → descriptor binding → Dispatch → result readback.

---

## 24. sRGB and Gamma Correction

### 24.1 Dual-Format Support

`VkContext` maintains two color formats at the same time:
- `colorFormatUnorm`: linear space (B8G8R8A8_UNORM)
- `colorFormatSrgb`: sRGB space (B8G8R8A8_SRGB)

### 24.2 Control Switches

| Parameter | Description |
|------|------|
| `mainFbSrgb` | Whether the main framebuffer uses the sRGB format (whether linear→sRGB encoding is done on screen write) |
| `linearizeSrgbImages` | Whether loaded textures are sRGB-linearized (`_SRGB` texture formats, decoded on sampling) |

### 24.2b Where Encoding Happens (Difference From the GL Backend)

Under LWJGL3, jME's GL/ANGLE backend sets the main framebuffer to **linear** (`setMainFrameBufferSrgb(false)`),
then renders the scene into an offscreen FBO, and finally `LwjglWindow` copies it to the window with `Blit.j3md` (`linearToSrgb()`).
In other words, GL's last encoding happens inside **a fullscreen blit shader**.

This backend has no such blit path, so it makes the main framebuffer itself sRGB:
the swapchain, `defaultPassKey`, and the main-window MSAA color attachment all use `_SRGB` formats,
and the hardware performs the linear→sRGB encoding on write (zero extra cost, with a curve identical to GL's `linearToSrgb`).

If this step is missed (for example, hardcoding `mainFbSrgb` to `false`), textures are still decoded to linear on sampling,
but the output side no longer encodes, so what appears on screen is the **unencoded linear value**—the image is visibly darker overall and dark areas are crushed
(measured `VK ≈ GL^2.14`, per-pixel residual < 1 LSB). This is the easiest pitfall: the data itself is linearly correct,
only the final encoding is missing.

### 24.3 Synchronizing With jME3 Settings

```java
// VulkanRuntimeState constructor
this.mainFbSrgb = settings.isGammaCorrection();
this.linearizeSrgbImages = settings.isGammaCorrection();

// VulkanContext.initContextFirstTime()
boolean gammaCorrection = settings.isGammaCorrection();
renderer.setLinearizeSrgbImages(gammaCorrection);
renderer.setMainFrameBufferSrgb(gammaCorrection);
```

Both switches only follow `AppSettings.isGammaCorrection()` (default `true`), matching GL's visible behavior:

| `gammaCorrection` | Texture format | Main framebuffer format | Screen result |
|---|---|---|---|
| `true` (default) | `_SRGB` (decoded on sampling) | `_SRGB` (encoded on write) | Matches GL/ANGLE |
| `false` | UNORM (raw values) | UNORM (no encoding) | Matches GL with gamma off |

At runtime the main framebuffer format can be overridden via `Renderer.setMainFrameBufferSrgb()`: the swapchain and pipelines are
rebuilt only when the **actual present format** changes (when the surface does not support `*_SRGB`, both switches map to the same UNORM format,
and no rebuild happens). `VkContext` prints the actually selected UNORM/sRGB formats at startup and emits a WARNING when the surface
lacks `*_SRGB`—in that case gamma encoding cannot be done and the image will be darker than with the GL backend.

---

## 25. Deferred Release Queue

### 25.1 VulkanDeferredReleaseQueue

Prevents crashes caused by the CPU destroying resources while the GPU is still using them:

```
resource destruction request (e.g. deleteFrameBuffer)
  │
  ├─ do not destroy immediately
  └─ register with deferredReleaseQueue
      └─ actually destroy once the associated frame slot comes around again
          └─ flushForFrame(frameIndex)
              └─ release all resources registered before that frame
```

### 25.2 Thread-Safe Implementation

```java
public final class VulkanDeferredReleaseQueue {
    // one independent concurrent queue per frame slot
    private final ConcurrentLinkedQueue<Runnable>[] buckets;
    
    // register a destruction action (thread-safe)
    public void enqueue(int frameIndex, Runnable releaseAction) {
        int bucket = frameIndex % buckets.length;
        buckets[bucket].add(releaseAction);
    }
    
    // release all resources accumulated for the specified frame slot
    public void flushForFrame(int frameIndex) {
        int bucket = frameIndex % buckets.length;
        ConcurrentLinkedQueue<Runnable> q = buckets[bucket];
        Runnable action;
        while ((action = q.poll()) != null) {
            action.run();  // execute cleanup operations such as vkDestroy*
        }
    }
    
    // force release of all resources (used at shutdown)
    public void flushAll() { ... }
}
```

**Key design**:
- A `ConcurrentLinkedQueue<Runnable>[]` array of length `MAX_FRAMES_IN_FLIGHT` (2)
- Frame index maps to bucket index via modulo, ensuring cyclic reuse
- `Runnable` encapsulates the concrete Vulkan destruction operation (such as `vkDestroyBuffer`, `vmaDestroyImage`)
- Lock-free design: `ConcurrentLinkedQueue` guarantees the safety of multi-threaded registration

### 25.3 Working With Frame Slots

```
frame loop:
  onFrameSlotBegin(frameIndex):
    deferredReleaseQueue.flushForFrame(frameIndex)
    └─ release all pending-destruction resources accumulated before the frameIndex slot
```

**Use cases**:

| Scenario | Registration time | Release time |
|------|----------|----------|
| Swapchain recreation | Old image/view destruction requests | At the start of the next frame on the same slot |
| Texture invalidation | `invalidateVkTexture()` | At the start of the next frame on the same slot |
| Mesh update | Old VBO/IBO on ring slot growth/downgrade rebuild | At the start of the next frame on the same slot |
| Framebuffer deletion | `deleteFrameBuffer()` | At the start of the next frame on the same slot |
| sRGB switch | Old pipeline/texture destruction | At the start of the next frame on the same slot |

Exceptions thrown by destruction actions are counted (`VulkanDeferredReleaseQueue.failureCount()`) and reported in
`[stats] dropped: releaseFailures=`, no longer silently swallowed.

---

## 26. Runtime Statistics

### 26.1 VulkanRuntimeStats

`VulkanRuntimeStats` provides metrics such as cache hit rates, compilation time, and per-frame-stage time, for diagnosing performance bottlenecks:

```java
public final class VulkanRuntimeStats {
    // SPIR-V reflection / pipeline layout cache
    public long reflectionHit, reflectionMiss, frameReflectionHit, frameReflectionMiss;
    public long layoutHit, layoutMiss, frameLayoutHit, frameLayoutMiss;

    // material descriptor cache
    public long materialHit, materialMiss, materialSetAlloc, materialSetWrite, materialPoolGrow;
    public long frameMaterialHit, frameMaterialMiss, frameMaterialSetWrite;

    // pipeline / shader compilation
    public long pipelineCreate, pipelineCacheHit, pipelineCreateNanos;
    public long shaderCompile, shaderCacheHit, shaderCompileNanos;

    // per-frame/cumulative work
    public long descriptorSetAlloc, drawCalls, frameDrawCalls;
    public long pipelineResolveHit, pipelineResolveMiss;
    public long emptyMeshSkipped, uboBytes;

    // cache pressure (performance signal, not counted as erroneous drops)
    public long materialEntryOverflow, samplerBindingOverflow;

    // Layer 3 structural share and merged execution
    public long instanceMergeEligibleRuns, instanceMergeEligibleDraws, instanceMergeTotalDraws;
    public long autoMergedGroups, autoMergedDraws, autoInstanceRangeFallback;

    // startup / persistence
    public long pipelineCacheSavedBytes, pipelineCacheLoadedBytes;
    public long runtimeInitNanos, firstFrameNanos;
    public long shaderAdaptNanos, shaderAdaptCount;

    // GPU and CPU frame stages
    public long gpuFrameNanos;
    public long frameWaitNanos, frameAcquireNanos, frameRecordNanos;
    public long frameSubmitNanos, framePresentNanos, frameBuildNanos;
    public long frameStageCount, swapchainImageCount;

    public void beginFrame() { ... }        // reset frame-level counters
    public void onFrameStages(...) { ... }  // accumulate the five CPU tail stages
    public String summary() { ... }         // [stats] multi-line summary (§34.5)
}
```

### 26.2 Metric Descriptions

| Metric category | Counters | Description |
|----------|--------|------|
| **Reflection cache** | `reflectionHit/Miss` | Global cache hit situation for SPIR-V reflection results |
| **Layout cache** | `layoutHit/Miss` | Cache hit situation for PipelineLayout |
| **Material cache** | `materialHit/Miss` | Global cache hit situation for material descriptor sets |
| **Material allocation** | `materialSetAlloc/Write` | Descriptor set allocation and write counts |
| **Pool growth** | `materialPoolGrow` | Number of material descriptor pool expansions |
| **Pipeline** | `pipelineCreate` / `pipelineCacheHit` / `pipelineCreateNanos` | Actual creation count, in-process hits, driver compile time |
| **Shader** | `shaderCompile` / `shaderCacheHit` / `shaderCompileNanos` | Actual compiles, SPIR-V disk hits, compile time |
| **Static pipeline resolve** | `pipelineResolveHit/Miss` | Hit rate of the value-signature fast path (§6.5) |
| **Frame stages** | `frameWait/Acquire/Record/Submit/Present/Build` | The five CPU-side frame tail stages + DrawCmd build time |
| **GPU** | `gpuFrameNanos` | Whole-frame GPU time (§31.5) |
| **Drops** | `[stats] dropped:` line | UBO overflow / queue full / copy full / deferred release failure; must all be 0 |

### 26.3 Access

```java
VulkanRuntimeStats stats = runtime.getStats();
long totalReflection = stats.reflectionHit + stats.reflectionMiss;
float reflectionHitRate = totalReflection > 0
    ? (float) stats.reflectionHit / totalReflection * 100f
    : 0f;

// or grab the human-readable summary directly
System.out.print(stats.summary());
```

---

## 27. Debugging and Validation Layers

### 27.1 Validation Layer

- Layer name: `VK_LAYER_KHRONOS_validation`
- Availability is auto-detected; runs degraded when unavailable
- Monitored levels: ERROR + WARNING

### 27.2 Debug Utils

- Extension: `VK_EXT_debug_utils`
- Callback: output via `java.util.logging`, prefix `[VK-VALIDATION][ERROR|WARN|INFO]`
  (ERROR → SEVERE, WARNING → WARNING, everything else → FINE)
- Monitored levels: ERROR + WARNING
- Message type: `VALIDATION`
- `gpuSmoke` treats `[VK-VALIDATION][ERROR]` as a failure marker

### 27.3 VkDebugFlags

`VkDebugFlags` provides compile-time debug switches controlling the various verbose log outputs:

```java
public final class VkDebugFlags {
    public static final boolean DISABLE_MATERIAL_CACHE = false;
    public static final boolean PIPELINE_CACHE_VERIFY =
            Boolean.getBoolean("jme3.vulkan.debug.pipelineCacheVerify");
    public static final boolean OVERRIDE_WRITE_PLAN = false;
    public static final boolean REFLECTION_COMPAT_VERBOSE_LOG = false;
    public static final boolean SHADER_PRINT_SOURCE = false;
    public static final boolean SHADER_PRINT_ONLY_ON_ERROR = true;
    public static final boolean SHADER_CHECK_PP_BALANCE = false;
    public static final boolean TRACE_VULKAN_LIFECYCLE = false;
    public static final boolean UBO_DEBUG_LOG = false;
    public static final int UBO_DEBUG_MAX_FRAMES = 5;
    public static final boolean UBO_DEBUG_HEXDUMP = false;
    public static final boolean VK_CONTEXT_INIT_LOG = false;
}
```

| Flag | Default | Description |
|------|--------|------|
| `TRACE_VULKAN_LIFECYCLE` | `false` | Logs of Vulkan resource lifecycle, deferred destruction, and frame scheduling timing |
| `DISABLE_MATERIAL_CACHE` | `false` | Disables the material descriptor cache (allocate/write a descriptor set on every draw; diagnostics only) |
| `PIPELINE_CACHE_VERIFY` | `false` (property `jme3.vulkan.debug.pipelineCacheVerify`) | Rebuilds the full key on every static pipeline cache hit and asserts equality (§6.5) |
| `OVERRIDE_WRITE_PLAN` | `false` | Forcibly overrides the reflection write plan (used to verify mis-binding scenarios) |
| `REFLECTION_COMPAT_VERBOSE_LOG` | `false` | Verbose logs for the reflection compatibility path (hash-only) |
| `SHADER_PRINT_SOURCE` | `false` | Prints the complete shader source to the console (including line numbers and the final injected #defines) |
| `SHADER_PRINT_ONLY_ON_ERROR` | `true` | `true`=print only on compile failure, `false`=print before compiling too |
| `SHADER_CHECK_PP_BALANCE` | `false` | Check `#if`/`#endif` balance before compiling |
| `UBO_DEBUG_LOG` | `false` | UBO debug master switch: prints UBO layout/binding offset/data write details for every draw call |
| `UBO_DEBUG_MAX_FRAMES` | `5` | Maximum number of frames to record UBO debug output; stops automatically after that |
| `UBO_DEBUG_HEXDUMP` | `false` | UBO debug: whether to output a hex dump of uboData floats |
| `VK_CONTEXT_INIT_LOG` | `false` | VkContext initialization phase logs: physical device info, format selection, VMA, etc. |

There are also several **property-driven** diagnostic switches (not part of `VkDebugFlags`):

| Property | Effect |
|---|---|
| `jme3.vulkan.debug.profiling` | Prints pass count, draw distribution by mesh implementation class, and Layer 3 structural share every frame |
| `jme3.vulkan.dumpUboLayout` | Prints the union UBO members of each pipeline |
| `jme3.vulkan.disableFastUboPack` | Falls back to the old `UboDataPacker` path for A/B comparison |
| `jme3.vulkan.debug.autoInstanceVerify` | Per-float verification of merged run ring memory bytes vs per-draw expected bytes (§37) |
| `jme3.vulkan.debug.formats` | Prints color/depth formats for every new `PassKey` |
| `jme3.vulkan.present` | Overrides present mode (§9.8.1) |
| `jme3.vulkan.swapchainImages` | Overrides the swapchain image count (A/B) |

### 27.4 Recommended External Debugging Tools

Comments in several places in the code indicate that external tools are recommended for in-depth debugging:
- **RenderDoc**: frame capture and analysis
- **Nsight Graphics**: NVIDIA GPU performance analysis
- The engine-level `pushDebugGroup` / `popDebugGroup` remain empty implementations

---

## 28. Platform Support and Native Libraries

### 28.1 Supported Operating Systems

| Platform | Architecture | Status |
|------|------|------|
| Windows | x64 | Fully supported |
| Windows | arm64 | Native library declared (not runtime-verified) |
| Linux | x64 | Fully supported |
| Linux | arm64 | Native library declared (not runtime-verified) |
| macOS | x64 (Intel) | Via MoltenVK |
| macOS | arm64 (Apple Silicon) | Via MoltenVK |

> Windows x86 / Linux arm32 native variants are not declared; those platforms must supply
> their own native libraries for shaderc/spvc/vma.

### 28.2 Native Library List

| Library | Purpose |
|-----|------|
| `lwjgl` | LWJGL core |
| `lwjgl-sdl` | SDL3 window/event/input |
| `lwjgl-vulkan` | Vulkan API bindings (Windows/Linux use the system loader) |
| `lwjgl-shaderc` | GLSL → SPIR-V compilation |
| `lwjgl-spvc` | SPIR-V reflection/decompilation (SPIRV-Cross) |
| `lwjgl-vma` | Vulkan memory allocator |

> `lwjgl-opengl` / `lwjgl-openal` / `lwjgl-jemalloc` / `lwjgl-glfw` no longer appear in this module's
> dependencies; GL-related symbols only appear inside jme3-lwjgl3 (the input/window layer).

### 28.3 macOS MoltenVK

On macOS, the Vulkan API is translated to the Metal API via MoltenVK:
- `lwjgl-vulkan`'s `natives-macos` / `natives-macos-arm64` include the MoltenVK runtime
- **SDL must be explicitly told where MoltenVK is**: SDL's cocoa backend only searches for the
  loader along dyld search paths (`vulkan.framework/vulkan`, `libvulkan.1.dylib`, `MoltenVK.framework/MoltenVK`,
  `libMoltenVK.dylib`), while LWJGL's `SharedLibraryLoader` extracts `libMoltenVK.dylib`
  into a temporary directory such as `$TMPDIR/lwjgl_*/`, so the two cannot see each other. Without bridging,
  `SDL_CreateWindow(..., SDL_WINDOW_VULKAN)` fails and throws
  `Failed to load Vulkan Portability library` (this text comes from SDL's
  offscreen/cocoa/uikit backends; its literal meaning has no direct relation to the real load failure cause).
  `VulkanContext.configureSdlVulkanLoader()` is called before `SDL_InitSubSystem`,
  calls `VK.getFunctionProvider()`, and hands `SharedLibrary.getPath()` to SDL via
  `SDL_HINT_VULKAN_LIBRARY`; an explicit `SDL_VULKAN_LIBRARY` environment variable or
  `-Djme3.vulkan.vulkanLibrary=<path>` takes precedence, and when LWJGL resolution fails only a warning is logged and
  SDL's own search behavior is kept. On Windows/Linux the same call just forwards the system loader
  (`vulkan-1.dll` / `libvulkan.so.1`) as-is, with unchanged behavior.
- **Block-compressed formats cannot be used as render targets**: Metal's
  color render target for `MTLPixelFormatBC3_RGBA_sRGB` directly throws a `Render Pipeline Descriptor Validation`
  assertion (`... is not color renderable`), and the process terminates immediately. The backend
  intercepts this early based on device format capabilities in `VulkanRuntimeFacade.getPassKey()` and provides texture/shader context
  (§21.6); attaching a DDS texture directly to a `FrameBuffer` is an application-side error.
- **The mip chain of compressed textures cannot be recomputed with blit**: `VkTextureFactory` used to call
  `vkCmdBlitImage` again to recompute after uploading a DDS with its own mip chain, and BC/ETC have no `BLIT_DST`.
  This illegal usage manifests on MoltenVK as the same Metal assertion from the previous item (blit is implemented
  via a render pass, and the compressed target becomes a color attachment), hence "loading a terrain DDS with mips crashes".
  Now mips are generated only when `generateMipLevels > 1` (no uploaded chain and the format supports blit),
  and the uploaded chain is kept as-is; `VulkanDdsTest` is the regression case (§29.1).
- **Primitive restart is always on**: Metal cannot disable primitive restart, so MoltenVK prints
  `[mvk-warn] ... Metal does not support disabling primitive restart.` for every pipeline with
  `primitiveRestartEnable = VK_FALSE`.
  `VulkanPipeline` now declares it as `true` uniformly (no effect for list topology), and the log no longer floods.

---

## 29. Test Cases

### 29.1 Runnable Demos (`src/test/java/com/jme3/lwjgl/test/`)

All demos support `-Djme3.vulkan.demo.frames=N` for auto-exit and
`-Djme3.vulkan.demo.validation=true` to toggle the validation layer.

The `gpuSmoke` list has **45** demos in total (`GpuSmokeRunner.DEMOS`):

| Group | Test class | Coverage |
|------|--------|----------|
| Smoke/context | `VulkanSmokeTest` / `VulkanHelloTest` | Minimal renderable path; `SimpleApplication` (zero render code on the app side, including FlyCam/StatsAppState) |
| Context regression | `VulkanContextRestartTest` / `VulkanContextResizeTest` | Renderer identity unchanged after restart; renderArea follows the real swapchain size after resize |
| Stock materials | `VulkanStockUnshadedTest` / `VulkanStockLightingTest` / `VulkanStockPbrTest` / `VulkanStockPbrIblTest` / `VulkanStockSkyTest` / `VulkanStockShaderNodesTest` | stock `Common/MatDefs/**` adapts with zero changes, IBL, ShaderNodes |
| Render targets | `VulkanRttTest` / `VulkanMrtTest` / `VulkanMsaaTest` / `VulkanMainMsaaTest` / `VulkanShadowTest` | RTT, MRT, offscreen MSAA resolve, main-window MSAA, depth-only shadow map |
| Offscreen readback | `VulkanOffscreenReadbackTest` / `VulkanCubeMapRtTest` | Read back immediately after an offscreen viewport; render 6 faces of an empty CubeMap + per-face readback |
| State and format | `VulkanStencilWireframeTest` / `VulkanInterleavedMeshTest` / `VulkanUboTest` | Stencil/wireframe, interleaved vertices, application UBO |
| Textures | `VulkanDdsTest` / `VulkanDynamicTextureTest` / `VulkanSamplerArrayTest` | BC1 + full mip chain, `Image.setUpdateNeeded()` / `Texture.setImage`, sampler arrays |
| Batching | `VulkanInstancingTest` / `VulkanFilterTest` | Instancing, `FilterPostProcessor` |
| Post-processing/particles/water | `VulkanBloomTest` / `VulkanParticleTest` / `VulkanWaterTest` | Bloom, particles (Triangle, not point sprites), WaterFilter |
| Deferred rendering | `VulkanDeferredTest` | G-buffer MRT → fullscreen composition (test-only matdef, §35.6) |
| Terrain | `VulkanTerrainTest` | `TerrainQuad` multi-LOD + `Terrain.j3md` splatting, asserting that LOD indices really are re-uploaded |
| Tessellation | `VulkanTessellationTest` | VS → TCS → TES → FS, `Mesh.Mode.Patch` + `patchControlPoints=4` |
| Geometry shader | `VulkanGeometryShaderTest` | VS → GS → FS; exits with `[skip]` when `Caps.GeometryShader` is absent |
| Five stages | `VulkanTessGeomTest` | VS → TCS → TES → GS → FS |
| GPU timing | `VulkanGpuTimerTest` / `VulkanPerStepGpuTimerTest` | Whole-frame + per-task timing; the heavy and light steps must yield different and ordered durations |
| Low-level API | `VulkanAuroraTest` / `VulkanMultiSetTextureTest` / `VulkanMultiSetTextureTest1` / `VulkanVariantTest` / `VulkanDynamicResourceScaleTest` / `VulkanUpdateBufferDataTest` | Native Vulkan shaders, multi-texture binding, dynamic resources, `updateBufferData` |
| Regression probes | `VulkanMaterialCacheProbeTest` / `VulkanParityTest` | Material cache key fallback exits 1; per-pixel parity (checksum mode by default) |
| Compute (self-skipping) | `VulkanComputeTest` / `VulkanSSBOTest` | Prints `[skip]` and calls `stop()` when `Shader.ShaderType.Compute` is absent |

Benchmarks/probes not in the `gpuSmoke` list:

| Class | Purpose |
|---|---|
| `VulkanDrawScaleBenchTest` | Draw-scale ladder benchmark (same/mixed/shared × N) |
| `VulkanDynamicMeshBenchTest` | Dynamic mesh upload (updateData vs replace) benchmark |
| `VulkanInstanceMergeProbeTest` | Layer 3 shared/rts sample scenes and fragmentation knobs (§37) |
| `DemoTextures` | Test resource helper class |

### 29.2 JUnit Tests (`src/test/java/com/jme3/renderer/vulkan/`)

`.\gradlew test` is entirely CPU-only. Besides the earlier coverage (`ShaderPipelineTest` really compiles
`Common/MatDefs/**`, `VulkanCapsTest`, `PassKeyTest`, `VkPipelineKeyTest`,
`UboPackingTest`, `VkFormatsTest`, `VertexDataConverterTest`, `MipmapLevelsTest`,
`FrontendStateTrackerTest`, `VertexLayoutResolverTest`, `ShaderNodesPipelineTest`),
it also includes:

| Test class | Coverage |
|---|---|
| `AutoInstanceMergeRuleTest` | The full set of Layer 3 merge predicates |
| `VkDeviceSelectorTest` | Device index/name matching |
| `DropCountersTest` | `[stats] dropped:` counter semantics |
| `MeshBufferStateTest` / `MeshRefreshDecisionTest` | Dynamic mesh four-state decision |
| `ParityDiffTest` | Parity image comparison |
| `SamplerArrayReflectionTest` | Sampler array reflection + layout signature |
| `VulkanTextureManagerUpdateTest` | In-place texture re-upload vs rebuild |
| `RuntimeTimeBaseTest` | `g_Time` source (jME Time vs backend elapsed) |
| `PointSpriteGuardTest` | POINT_SPRITE diagnostic positive and negative cases |
| `ShaderAdapterDiskCacheTest` / `ShaderAdapterDiskCacheKeyTest` / `SpirvDiskCacheTest` | Two-level disk cache keys/corruption fallback |
| `SrgbDefineInjectionTest` | sRGB define injection |
| `TextureFingerprintTest` | Unit 3..15 fingerprints |
| `VulkanPipelineCacheStoreTest` | Blob header validation/cleanup |
| `VKRendererRebindTest` | Renderer rebinding after context restart |
| `VulkanCapsTest` / `VulkanRuntimeOptionsTest` | Conditional Caps declaration, property parsing |
| `WindowHostContractTest` | `WindowHost` does not leak the `LwjglWindow` type |

### 29.3 GPU Smoke

`.\gradlew gpuSmoke` starts an independent JVM for each demo (default `frames=60`,
`validation=true`, `requireValidation=true`), with logs written to `build/gpu-smoke/`.
Failure criteria:

- Non-zero exit, timeout
- Log hits `Validation Error` / `[VK-VALIDATION][ERROR]` / `VK_ERROR` /
  `Exception in thread` / `AssetNotFoundException`
- Any counter in a `[stats] dropped:` line > 0
- Early exit without printing `[skip]` (a legal skip when compute/GS capability is missing)

`-PgpuSmokeOnly=A,B` runs only the specified demos, `-PgpuSmokeFrames=N` adjusts the frame count.

---

## 30. Shader Resource Files

### 30.1 Resource Directory Structure (Current Actual Layout)

```
src/main/resources/
└── com/jme3/asset/Vulkan.cfg          # Vulkan asset configuration

src/test/resources/
├── TestJ3md/                          # custom matdefs used only by tests
│   ├── Aurora.{j3md,vert,frag}        # hand-written Vulkan native shaders (VULKAN_NATIVE fast path)
│   ├── MRT.{j3md,vert,frag}           # multiple render targets
│   ├── UboBuffer.{j3md,vert,frag}     # application UBO
│   ├── SamplerArray.{j3md,vert,frag}  # sampler array
│   ├── DeferredGBuf.* / DeferredShade.* # deferred rendering G-buffer + composition
│   ├── Geom/SimpleGeom.*              # geometry shader
│   └── Tess/SimpleTess.* / TessGeom/FiveStage.*  # tessellation and five stages
├── Textures/test_bc1_mips.dds         # DDS/BC1 + full mip chain
└── parity/main-1280x720.png           # parity reference image
```

The backend **no longer** ships its own `VkCommon/` resource tree: the former 195 files of `VkCommon/MatDefs/**`,
`VkCommon/ShaderLib/**`, and `VkCommon/Textures/**` have all been deleted, and stock materials use
`Common/MatDefs/**` and `Common/ShaderLib/**` from the jME3 core packages directly.

### 30.2 Reusing Standard jME3 Shaders

| Resource | Source | Description |
|------|------|------|
| `Common/MatDefs/**` | `jme3-core` | No modification; converted at runtime by the adaptation pipeline of §30.3 |
| `Common/ShaderLib/**` (including `GLSLCompat.glsllib`) | `jme3-core` | Same as above; `#include` is expanded by jME3's AssetManager |
| `TestJ3md/Aurora.*` etc. | This repo's `src/test/resources` | Hand-written Vulkan native shaders (with `layout(set=…)`, skipping adaptation). Currently includes `Aurora`, `SamplerArray`, `Deferred*`, `Geom/SimpleGeom`, `Tess/*`, `TessGeom/*` |
| `TestJ3md/{MRT,UboBuffer}.*` | This repo's `src/test/resources` | Dedicated to testing MRT and the application UBO |

> Historical files that have been deleted: the `VK*` matdef series (`VKLighting`/`VKUnshaded`/`VKPreShadow`…),
> `VK`-prefixed glsllibs such as `VKGLSLCompat.glsllib`, and the `org/lwjgl/demo/vulkan` example shaders.
> Referencing them based on the old docs yields an `AssetNotFoundException` at startup.

### 30.3 Shader Adaptation Pipeline (VulkanShaderAdapter)

`VulkanShaderAdapter` no longer extends `Glsl300ShaderGenerator` and does not generate new source; it rewrites
**jME3's GLSL as-is** into a form compilable on Vulkan:

```
original jME3 GLSL (#version 100/150/300 …, default-block uniforms allowed)
  │
  ├─ 1. GlslToSpirv.compileOpenGl : Shaderc, OpenGL 4.5 target (default-block uniforms allowed)
  │
  ├─ 2. SpirvCrossGlsl     : SPIR-V → SPIRV-Cross → normalized GLSL 450
  │
  ├─ 3. VulkanShaderNormalizer
  │      ├─ move the union UBO to layout(set = 0, binding = 0) (std140, dropping unreferenced members)
  │      ├─ unify samplers to layout(set = 1, binding = N)
  │      ├─ reorder in/out locations by name (vertex ↔ fragment alignment)
  │      ├─ assign locations 0..N-1 to multiple fragment outputs in declaration order (MRT)
  │      ├─ per-object uniforms can be partitioned into push_constant (§14.2b)
  │      └─ when autoInstance is on, union UBO → `readonly buffer` SSBO (§37)
  │
  └─ 4. GlslToSpirv.compileVulkan (Vulkan 1.2 target) → SPIR-V → reflection (§11.3)
```

Skip condition: if `layout(set = ...)` already appears in any stage's source, or `#define VULKAN_NATIVE` is defined by hand
(i.e. this repo's `TestJ3md/Aurora.*`), the Vulkan native fast path is taken directly.

Switch: `-Djme3.vulkan.shaderAdapter=false` disables adaptation entirely (only shaders that are already
Vulkan native are accepted). On failure `GlslToSpirv` prints the offending source to aid diagnosis.

#### 30.3.1 Two-Level Disk Cache (Cold Start Optimization)

Every step of the adaptation pipeline is deterministic, so the results can be reused across processes. The implementation is two-level,
both under the same cache root directory (see §34.4):

| Level | Class | Directory | Key | Cost saved |
|---|---|---|---|---|
| ① Adaptation result | `ShaderAdapterDiskCache` | `adapter/adapter-v5-<sha256>.bin` | `(schema=5, vert, tesc, tese, geom, frag)` | Shaderc(OpenGL 4.5) + SPIRV-Cross + normalization (about 660 ms / 3 sets of PBR materials) |
| ② Final SPIR-V | `SpirvDiskCache` | `spv/spv-v5-<stage>-<sha256>.spv` | `(schema=5, stage, adapted GLSL)` | Shaderc(Vulkan 1.2) final compile (about 590 ms / 6 stages) |

On a ① hit, `VulkanShaderAdapter.adapt()` returns the cached result directly; on a ② hit,
`VulkanShaders` builds the `VkShaderModule` from the cached SPIR-V, skipping compilation entirely.
Both validate their content (① magic + version, ② SPIR-V magic + length 4-byte aligned);
corrupted entries are deleted and fall back to regeneration. `VulkanCacheDirectory` resolves the root directory in one place.
① keeps at most 512 entries / 4 MB each, ② keeps at most 1024 entries / 8 MB each, and entries beyond the limit are deleted by mtime.

Measured (RTX 3070 Ti, `VulkanStockPbrTest` 20 frames, `-Djme3.vulkan.stats=true`):

| Metric | First run | Second run |
|---|---|---|
| GLSL adaptation | 695 ms (3 times) | **10.7 ms (3 disk hits)** |
| Final SPIR-V compile | 589 ms (6 times) | **0 ms (6 hits)** |
| init → first frame | 2334 ms | **1071 ms (−54%)** |

### 30.4 ShadercUtil (Shader Compilation Utility)

`ShadercUtil` wraps Shaderc shader compilation and SPIR-V generation:

```
ShadercUtil.glslToSpirvFromString(source, virtualPath, stage)
  │
  ├─ 1. create the Shaderc compilation environment
  │   └─ shaderc_compile_options_set_target_env(VULKAN, SPIR_V_1_4)
  │
  ├─ 2. configure compilation options
  │   ├─ target: Vulkan 1.2 / SPIR-V 1.4
  │   ├─ optimization: none (preserve variable names for reflection)
  │   └─ include paths: resolve #include directives
  │
  ├─ 3. compile
  │   └─ shaderc_compile_into_spv()
  │
  ├─ 4. error handling
  │   ├─ compile failure → output error log + throw exception
  │   └─ optional: SHADER_CHECK_PP_BALANCE checks #if/#endif balance
  │
  └─ 5. return the SPIR-V ByteBuffer
```

**Key configuration**:
- Target environment: `VULKAN` / `SPIR_V_1_4`
- Optimization level: none (`shaderc_optimization_level_zero`), ensuring reflection can obtain complete variable names
- Optional features: `SHADER_PRINT_SOURCE` prints the final source, `SHADER_CHECK_PP_BALANCE` checks preprocessor directive balance

**GLSL source must not go through `MemoryStack`**: LWJGL's thread-local `MemoryStack` (`Configuration.STACK_SIZE`,
64 KiB by default) does not grow, and `nmalloc` beyond bounds immediately throws `OutOfMemoryError: Out of stack space.`.
The `CharSequence` overload of `shaderc_compile_into_spv` encodes the entire source onto the stack via `stack.nUTF8()`,
and `Common/MatDefs/Light/PBRLighting.frag` is already 58,609 bytes after expanding `#import` (about 57 KiB,
measured value, jme3-core 3.10.0-beta3); adding defines then consumes about 90% of the stack, and a few more KB (more defines,
code generated by `ShaderNodes`, or a larger custom fragment) will crash directly at
`SinglePassAndImageBasedLightingLogic`'s first compilation.
Therefore `GlslToSpirv.compile` (the two semantic compiles, OpenGL/Vulkan) and
`ShadercUtil.glslToSpirvFromString` (the raw path) were both changed to:

```java
ByteBuffer src = memUTF8(finalSource, false);   // off-heap, not on the stack
try (MemoryStack stack = MemoryStack.stackPush()) {
    res = shaderc_compile_into_spv(compiler, src, kind,
            stack.UTF8("frag.glsl"), stack.UTF8("main"), options);  // only a few dozen bytes on the stack
} finally {
    memFree(src);
}
```

The encoded bytes are exactly the same as with the old `CharSequence` overload, so the SPIR-V output is unchanged,
and the `SCHEMA_VERSION` of `ShaderAdapterDiskCache` / `SpirvDiskCache` does not need to be bumped.
`ShaderPipelineTest.largeShaderSourcesAreNotLimitedByTheThreadStack` guards this regression with > 96 KiB sources.
The user-side temporary workaround is to enlarge the LWJGL stack (`-Dorg.lwjgl.system.stackSize=256`, in KiB),
but that is only a bypass, not a fix.

---

## 31. Design Decisions and Trade-offs

### 31.1 Why SDL3 instead of GLFW

| Dimension | GLFW | SDL3 |
|------|------|------|
| Vulkan support | Native | Native |
| Gamepad | Basic | Full (SDL_GameController) |
| Cross-platform consistency | Good | Better |
| Event model | Callback-based | Polling-based (more flexible) |
| Maintenance activity | Medium | High |

### 31.2 Why Dynamic Rendering

- No need to create `VkRenderPass` and `VkFramebuffer` objects
- Fewer API call overheads
- More flexible attachment configuration
- Vulkan 1.3 core / KHR extension

### 31.3 Why SPIR-V reflection instead of manual binding

- After a shader change there is no need to manually sync the Java-side binding code
- Automatically extracts the set/binding layout, reducing human error
- Supports arbitrarily complex shader resource structures
- UBO member offsets are computed automatically

### 31.4 Why MAX_FRAMES_IN_FLIGHT = 2

- Balances CPU-GPU parallelism against memory usage
- 2 frames in flight are enough to hide CPU submit latency
- More frames in flight increase latency and VRAM consumption

### 31.5 Why GPU Profiling is not implemented

Comments in several places in the code state:
```
// This is the GPU timeline profiler built into the JME3 engine.
// Implementing it in Vulkan requires VkQueryPool timestamps,
// plus out-of-order queue synchronization handling, which is extremely poor value.
// Modern development should just use external tools such as RenderDoc or Nsight.
```

**Current state (different from the comment above)**: the backend already implements **per-task** GPU timing,
carried by `runtime/GpuTaskProfiler` (`Caps.GpuTimerQuery` + `Renderer.startProfiling/stopProfiling/getProfilingTime`).

- `VkContext.initTimestampQueries` / `beginFrameTimestamps` / `endFrameTimestamps` /
  `readFrameTimestamps` handle **whole-frame** timing: each frame slot occupies one pair of timestamp queries
  (`timestampBase(slot) = slot * 2`); `DefaultFrameRecorder` writes one at frame start and one at frame end,
  and the result is exposed via `VulkanRuntime.getStats().gpuFrameNanos`.
- `GpuTaskProfiler` handles the timing of **each profiler task**: every slot has
  `capacity × 2` queries (`capacity` defaults to 128, halved step by step down to 8 if creation fails),
  and at frame start `vkCmdResetQueryPool` clears that slot's range.
- `Renderer.startProfiling(taskId)` merely records the id into `DrawQueue.activeProfileTask`;
  every `DrawCmd` enqueued afterwards carries `profileTaskId`. At frame end `DefaultFrameRecorder`
  finds the first/last draw of each task in **actual record order** (pass → opaque → transparent),
  and `DrawExecutor` writes `vkCmdWriteTimestamp` before and after them
  (`TOP_OF_PIPE` for begin, `BOTTOM_OF_PIPE` for end).
- Nested steps (frame ⊃ viewport ⊃ bucket) therefore naturally overlap in time; steps with no draws
  (such as `ProcessQueues`) write no query, `isTaskResultAvailable` returns `false`,
  the jME panel shows `0.00`, and the whole-frame time is **no longer** copied into every row.
- Results arrive 1~2 frames late: `VulkanFrameDriver` waits for that slot's fence and only then calls
  `collectGpuTimestamps(slot)` → `GpuTaskProfiler.collect(slot)` (per task, pairwise
  `vkGetQueryPoolResults`, so one unwritten query does not make the whole range `VK_NOT_READY`).
- Steps with no draws at all (`ProcessQueues`/`ProcessInput` and the like) write no query,
  but `startProfiling` records the id into `DrawQueue.declaredProfileTasks`, and collection gives those
  ids a 0 result marked as "available", so that the `DetailedProfiler` id pool can be recycled normally;
  otherwise the pool would be exhausted every frame and re-allocate the same batch of ids, with multiple steps sharing the same query pair.
- To see the current pass/draw breakdown use `-Djme3.vulkan.debug.profiling=true`.

Key constraint: **a slot's queries can only be read after that slot's own frame has been submitted and
returned from its fence**. The two in-flight fences are created with `VK_FENCE_CREATE_SIGNALED_BIT`, so for the
first two frames after startup `vkWaitForFences` returns immediately, while the queries have not yet been
`vkCmdResetQueryPool`-ed (the reset sits in a command buffer that has not been submitted yet); reading them is API misuse
(the validation layer reports `query not reset`). Therefore `VulkanFrameDriver` calls
`markGpuTimestampsSubmitted(slot)` after a successful `vkQueueSubmit`, and `readFrameTimestamps` returns 0 directly
for slots that have not been submitted yet; an empty first-frame timing statistic is expected behavior (the 60-frame
`VulkanGpuTimerTest` gets about 58 samples).
`gpuSmoke` also treats `[VK-VALIDATION][ERROR]` as a failure marker, preventing such problems from slipping back in (VVL's
prefix is `[VK-VALIDATION][ERROR]`; the old `validation error` marker does not match).

### 31.6 Transparent object depth handling

Depth test/write **follows jME's `RenderState` directly**; the backend no longer additionally forces depth off for
`blendMode != Off` (older versions did, which overrode explicit application configuration):

```java
// VkPipelineKey stores RenderState's depthTest/depthWrite directly
boolean hasDepth = key.passKey.depthFormat != VK_FORMAT_UNDEFINED;
boolean depthTest = hasDepth && key.depthTest;
boolean depthWrite = hasDepth && key.depthWrite;
```

Whether something is transparent only affects **DrawQueue classification** (`blend != Off` → transparent list, preserving submit order)
and Layer 3 merge eligibility; it does not affect pipeline depth state. When specific transparent behavior is needed, the material
declares it itself via `additionalRenderState`, consistent with the GL backend.

### 31.7 Dynamic Mesh update handling

`VKRenderer.renderMesh()` no longer calls `updateBufferData(vb)` per buffer, but instead
`meshManager.refresh(mesh)` handles everything in one place (§15.5):

```java
// 1. Drop empty meshes (atlas pages unused by BitmapText)
if (mesh.getVertexCount() == 0) { stats.emptyMeshSkipped++; return; }

// 2. Sync both kinds of "the data changed"
VkMeshGpu gpu = runtime.refreshMeshBuffers(mesh);
//   - Same VertexBuffer.updateData() → write the current frame's ring slot
//   - clearBuffer+setBuffer / whole index replacement → four-state MeshBufferState decision

// 3. Build the DrawCmd directly from the refreshed GPU handle (saves one MeshKey lookup)
DrawCmd dc = drawCmdBuilder.build(mesh, lod, count, instanceData, snap, gpu);
```

Scenarios that frequently modify NIO Buffers — BitmapText, particle systems, terrain LOD — sync through this mechanism;
`refresh()` returns null when there is no cache, on degradation, or during rebuild, and in that case `build` falls back to an internal lookup.

---

## 32. Architecture Refactoring Record (v3.10.0-SNAPSHOT)

### 32.1 Package structure reorganization

| Change | Description |
|------|------|
| `frame/` → `render/` | Frame-rendering related classes renamed package; `DrawQueue` moved in from `queue/` |
| `context/` → `window/` | Window system classes (`VulkanContext`, `SdlWindow`) split out of context |
| `binding/api\|cache\|impl\|provider/` → `binding/` | Flattened, 4 levels of subpackages removed |
| `resource/` → `resource/` + `resource/manager/` + `descriptor/` | The God package split into three layers: factories + managers + descriptors |
| **Standalone project** (from `0.0.4`) | Split out of the jMonkeyEngine repository; this repository's implementations of `com.jme3.system.**` and `com.jme3.input.lwjgl.**` removed, entry point converged to `com.jme3.renderer.vulkan`; window hosting converged into `WindowHost` |
| `system/lwjgl/Sync` → `renderer.vulkan.util.FrameLimiter` | Frame limiter migrated along with the project |
| Release form | Binary jar (`io.github.icyboxs:jme3-lwjgl3-vulkan`); sources/javadoc are placeholder packages |

### 32.2 Interface-oriented design

| Interface | Implementation | Package |
|------|------|-----|
| `MeshManager` | `VulkanMeshManager` | `resource/manager/` |
| `TextureManager` | `VulkanTextureManager` | `resource/manager/` |
| `SamplerManager` | `VulkanSamplerManager` | `resource/manager/` |
| `FrameBufferManager` | `VulkanFrameBufferManager` | `resource/manager/` |
| `RenderTargetManager` | `VulkanRenderTargetManager` | `resource/manager/` |
| `MaterialManager` | `VulkanMaterialManager` | `resource/manager/` |
| `BufferObjectManager` | `VulkanBufferObjectManager` | `resource/manager/` |
| `PipelineManager` | `VulkanPipelineManager` | `resource/manager/` |

The manager fields of `VulkanRuntimeState` have been changed to **private + interface type + getter/setter**;
callers (Facade, Runtime, Lifecycle) access them uniformly through interfaces, decoupling from concrete implementations.

### 32.3 Extraction and splitting

| Extracted class | Source class | New package |
|----------|------|------|
| `ShadercUtil` | `VKUtil` | `util/` — Shaderc compilation related methods separated out |
| `GlslToSpirv` | Inside `VulkanShaderAdapter` | `shader/` — entry point for the two semantic compilations |
| `VkDeviceSelector` | `VkContext` | `context/` — device selection/extension checks/format probing |
| `PixelReader` | `VkTextureFactory` | `resource/` — GPU→CPU pixel readback |
| `VkFormats` | Mappings scattered across resource classes | `resource/` — the single `Image.Format` ↔ `VkFormat` mapping |
| `VkPushConstantLayout` | `VkUboLayout` | `resource/` — per-object push constant layout |
| `VertexDataConverter` | Various upload paths | `resource/manager/` — vertex de-interleaving/normalization |
| `MaterialResolvePlan` | `DrawCmdBuilder` | `cmd/` — material color/texture/Uniform resolution |
| `TextureFingerprint` | Inlined in `DrawCmdBuilder` | `cmd/` — units 3..15 fingerprint (C7b) |
| `MaterialSetKey` / `FrameSetKey` | `PlanDrivenSetResolver` | `binding/` — top-level cache keys |
| `ShaderAdapterDiskCache` / `SpirvDiskCache` | New | `shader/` — two-level disk cache |
| `VulkanCacheDirectory` / `VulkanPipelineCacheStore` | New | `util/` — cache directory and pipeline blob |
| `GpuTaskProfiler` | Inline queries in `VkContext` | `runtime/` — per-task GPU timing |
| `FrameLimiter` | `system/lwjgl/Sync` | `util/` — CPU frame rate limiting |
| `WindowHost` | New | `window/` — window host contract |

### 32.4 Constructor injection

| Class | Change |
|-----|------|
| `VKRenderer` | Constructor changed to `(VulkanRuntime, DrawCmdBuilder, DefaultDescriptorSetBinder)`; `DrawExecutor` and `DefaultFrameRecorder` are assembled inside the constructor. Subcomponents are created and injected in `VulkanContext.createContext()`. |

---

## 33. Device Capabilities and Data Mapping

### 33.1 Source of capabilities: VulkanDeviceLimits

Immediately after `vkGetPhysicalDeviceProperties`, `VkContext` copies
`VkPhysicalDeviceLimits` into an immutable `VulkanDeviceLimits` (a pure Java object).
There are two reasons: the local struct must be freed right away; and `VulkanCaps` must be verifiable in unit tests without a GPU.

```
VkPhysicalDeviceProperties
  └─ VkPhysicalDeviceLimits
       ↓  VkContext (one-time copy, then props.free())
     VulkanDeviceLimits (final fields)
       ↓  VulkanCaps.populate(caps, limits, device)
     jME Renderer.getCaps() / getLimits()
```

### 33.2 Limits mapping table

| jME Limits | Source | Conversion / clamping |
|---|---|---|
| `TextureSize` | `maxImageDimension2D` | Direct |
| `CubemapSize` | `maxImageDimensionCube` | Direct |
| `RenderBufferSize` | `maxFramebufferWidth/Height` | Take the smaller of the two |
| `FrameBufferAttachments` / `FrameBufferMrtAttachments` | `maxColorAttachments` | Direct |
| `FrameBufferSamples` / `ColorTextureSamples` / `DepthTextureSamples` | `framebufferColorSampleCounts ∩ framebufferDepthSampleCounts` | Take the highest power of 2, not exceeding 8 (verified path); the actual main window sample count is in `mainSampleCount` |
| `VertexAttributes` | `maxVertexInputAttributes` | Direct |
| `VertexTextureUnits` / `FragmentTextureUnits` | `maxPerStageDescriptorSamplers` | Clamped to 32 (Vulkan often reports 1048576 = unlimited) |
| `VertexUniformVectors` / `FragmentUniformVectors` | `maxUniformBufferRange / 16` | Clamped to [256, 16384] |
| `UniformBufferObjectMaxBlockSize` | `maxUniformBufferRange` | Direct |
| `ShaderStorageBufferObjectMaxBlockSize` | `maxStorageBufferRange` | uint32 → `Integer.MAX_VALUE` (avoid overflowing to -1) |
| `TextureAnisotropy` | `maxSamplerAnisotropy` | Round, minimum 1 |
| `UniformBufferObjectMax*Blocks` / `ShaderStorageBufferObjectMax*Blocks` | `maxPerStageDescriptor*Buffers` | Clamped to 32 |

Device features → Caps:

| Feature | Cap |
|---|---|
| `tessellationShader` | `Caps.TesselationShader` |
| `geometryShader` | `Caps.GeometryShader` |
| `maxSamplerAnisotropy > 1` | `Caps.TextureFilterAnisotropic` |
| `timestampValidBits > 0` | `Caps.GpuTimerQuery` (`VkContext` additionally requires a successfully created query pool) |

`Caps.FrameBufferMultisample` is only declared when the device genuinely supports more than one sample count; with no device
(offline unit tests) it falls back to `VulkanDeviceLimits.conservativeDefaults()`, with values identical to the old hard-coded ones.

### 33.2.1 Declared Caps and items deliberately not declared

| Declared | Basis |
|---|---|
| `TextureArray` | `VulkanTextureManager`/`VkTextureFactory` support 2D arrays (including per-layer upload) |
| `FloatTexture` / `HalfFloatTexture` / `IntegerTexture` / `PackedFloatTexture` / `SharedExponentTexture` | `VkFormats` maps `RGB16F`/`RGBA32F`/`R8I..RGBA32UI`/`RGB111110F`/`RGB9E5` |
| `TextureCompressionS3TC` / `RGTC` / `BPTC` / `ETC1` / `ETC2` | `VkFormats` maps BC1-3/BC4-5/BC6H-7/ETC1-2 |
| `Depth24` / `Depth32` / `FloatDepthBuffer` / `PackedDepthStencilBuffer` | `VkFormats` maps `Depth24`→`D24S8`, `Depth32F`→`D32_SFLOAT` |
| `FrameBufferBlit` | `copyFrameBuffer`/mip generation go through `vkCmdBlitImage` |
| `SeamlessCubemap` | Vulkan core behavior |
| `TextureShadowCompare` | Sampler `compareEnable` (shadow compare) |
| `Srgb` | Both swapchain and textures support `_SRGB` |
| `UniformBufferObject` / `ShaderStorageBufferObject` | UBO/SSBO descriptor path |
| `IntegerIndexBuffer` | 16/32-bit indices |
| `VertexBufferArray` / `MeshInstancing` | Multiple VBOs / instanced input |
| `TextureFilterAnisotropic` | **Conditionally declared**: only when the device has `maxSamplerAnisotropy > 1` (`VkContext` also enables the feature in that case) |
| `TesselationShader` / `GeometryShader` | **Conditionally declared**: when the device features `tessellationShader` / `geometryShader` are available (GS is usually missing on MoltenVK) |
| `Multisample` | **Conditionally declared**: main window `mainSampleCount > 1` (§35.5) |
| `FrameBufferMultisample` | Declared when the device supports more than one sample count (offscreen FBO MSAA) |

| Deliberately not declared | Reason |
|---|---|
| `TextureMultisample` | `sampler2DMS` multisample texture sampling is not supported |
| `TextureBuffer` | Uniform texel buffers are not supported |
| `FloatColorBuffer*` / `HalfFloatColorBuffer*` | Floating-point color attachments are unverified; declare them once a corresponding demo exists |
| `ColorBufferFloat` (full-precision FBO blending) | The `shaderFloat64`/float-blend related features are not declared |

### 33.3 Format mapping: VkFormats

`VkFormats` is the single mapping point for jME `Image.Format` ↔ `VkFormat`, covering:

- 8-bit: `Luminance8`/`Luminance8Alpha8`/`RGB8`/`RGBA8`/`BGR8`/`ABGR8` and their sRGB variants
- Floating point: `RGB16F`/`RGBA16F`/`RGB32F`/`RGBA32F`/`R16F`/`RG16F`…
- Packed: `RGB111110F`, `RGB9E5`, `RGB5A1`
- Integer: `R8I`…`RGBA32UI`
- Compressed: `DXT1/3/5` (BC1/2/3), `BC4`/`BC5` (RGTC), `BC6H`, `BC7`, `ETC1/2`
- Depth: `Depth16`/`Depth24`/`Depth32F`, `Depth24Stencil8`

`formatSupportsStorage()` enables `STORAGE_IMAGE` only for ordinary unorm/float formats;
`canGenerateMipmaps()` excludes compressed/packed formats (they must upload the full mip chain).
mip generation only happens when the upload chain is missing and `MinFilter` requires mips (`generateMipLevels > 1`):
images that come with their own mip chain, such as DDS, are uploaded as-is per the file contents and are no longer recomputed by
`vkCmdBlitImage` (block-compressed formats have no `BLIT_DST`; recomputing is illegal usage).

### 33.4 Vertex data conversion: VertexDataConverter

At upload time, jME's vertex buffers are **de-interleaved** into tightly packed float32 (preserving the
`Type.InstanceData` instance rate), supporting:

`VertexBuffer.getStride()/getOffset()`, `Type.InterleavedData`, normalized
`Byte`/`Short`/`Int`, `Half`, `Double`.

On the pipeline side (`VulkanPipeline`), attributes wider than vec4 (such as `mat4 inInstanceData`) are split into several consecutive
vec4 attribute descriptions.

---

## 34. Entry Points and Runtime Options

### 34.1 Three ways of integration

| Way | Code | Description |
|---|---|---|
| Launcher | `java -cp ... com.jme3.renderer.vulkan.VulkanLauncher <AppMain>` | No application code changes |
| One-line setup | `settings.setCustomRenderer(VulkanContext.class)` | or `VulkanRuntimeOptions.apply(settings)` |
| System delegate | `JmeSystem.setSystemDelegate(new VulkanSystemDelegate())` | Old style, still supported |
| Renderer name | `settings.setRenderer(VulkanSystemDelegate.RENDERER_NAME)` (`"icyboxs.Vulkan"`) | Used together with the system delegate |

`VulkanBackend` is for embedding scenarios where "the caller holds the SDL window itself":
`createContext(settings)` / `createRuntime(settings, sdlWindow)` / `createRenderer(runtime)`.

**Window host abstraction**: the contract between backend and window is converged in `window/WindowHost`
(window handle, pixel size, renderable state, title, `VulkanRuntime`/`Renderer`).
`VulkanContext` still extends `LwjglWindow` for now to reuse its thread lifecycle and SDL input,
but **all other backend code depends only on `WindowHost`**; `WindowHostContractTest` asserts that this interface
does not leak `LwjglWindow` types, preventing version coupling from leaking back in through the new interface.
If it is later changed to a self-implemented `JmeContext`, it only needs to keep implementing that interface.

**Diagnostics for window creation failure**: when `SDL_CreateWindow(..., SDL_WINDOW_VULKAN)` fails,
`VulkanContext` no longer just rethrows `SDL_GetError()`, but attaches the current SDL video driver,
the list of available drivers and the effective `SDL_HINT_VULKAN_LIBRARY`. The reason is that when SDL cannot get a desktop it
**silently falls back to the `offscreen` driver**, and that driver's failure to load Vulkan reports exactly
`Failed to load Vulkan Portability library` (macOS wording, but it also appears on Windows);
looking only at the error text would misdiagnose it as "Vulkan is not installed". When the driver name is `offscreen`/`dummy`,
the exception adds a note about "no available desktop session / `SDL_VIDEO_DRIVER` is set".
On the success path the driver name goes to the `FINE` log. The macOS MoltenVK path bridge is covered in §28.3.

### 34.2 Property switch table

| Property | Default | Effect |
|---|---|---|
| `jme3.renderer=vulkan` | Not set | Selects this backend (also accepts the environment variable `JME3_RENDERER`) |
| `jme3.vulkan.shaderAdapter` | `true` | Whether to adapt standard GLSL into Vulkan GLSL |
| `jme3.vulkan.pushConstants` | `false` | Per-object uniform goes through push constants (§14.2b) |
| `jme3.vulkan.autoInstance` | `false` | Layer 3 instance SSBO merging (§37); forced to false when the device gate fails |
| `jme3.vulkan.debug.autoInstanceVerify` | `false` | Merge execution self-check (debug only) |
| `jme3.vulkan.validation` | `false` | Enables `VK_LAYER_KHRONOS_validation` |
| `jme3.vulkan.requireValidation` | `false` | Fail outright when the validation layer/`VK_EXT_debug_utils` is missing |
| `jme3.vulkan.stats` | `false` | Print the `[stats]` summary on exit (§34.5) |
| `jme3.vulkan.pipelineCache` | `true` | Whether to persist `VkPipelineCache` to disk (§34.4) |
| `jme3.vulkan.pipelineCacheDir` | System cache directory | Overrides the blob storage directory |
| `jme3.vulkan.pipelineCacheMaxMb` | `32` | Byte limit for a single blob |
| `jme3.vulkan.shaderCache` | `true` | Whether to cache GLSL adaptation results and the final SPIR-V (§30.3.1) |
| `jme3.vulkan.passFormatCheck` | `error` | Color/depth attachment format check: `error` throws (default, §21.6), `warn` only warns, `off` disables |
| `jme3.vulkan.debug.formats` | `false` | Prints color/depth formats for every new `PassKey` |
| `jme3.vulkan.debug.profiling` | `false` | Prints per-frame pass count / mesh distribution / Layer 3 share |
| `jme3.vulkan.debug.pipelineCacheVerify` | `false` | On a static pipeline cache hit, rebuild the full key and assert |
| `jme3.vulkan.dumpUboLayout` | `false` | Prints the union UBO members of every pipeline |
| `jme3.vulkan.disableFastUboPack` | `false` | Fall back to the old UBO packing path for A/B |
| `jme3.vulkan.vulkanLibrary` | Not set | Overrides the Vulkan loader path handed to SDL (`SDL_HINT_VULKAN_LIBRARY`, §28.3) |
| `jme3.vulkan.device` | Not set | Physical device index or name substring (also accepts `JME3_VULKAN_DEVICE`) |
| `jme3.vulkan.present` | Not set | `fifo` / `mailbox` / `immediate` (§9.8.1) |
| `jme3.vulkan.swapchainImages` | Driver `minImageCount` | Overrides swapchain image count (A/B) |
| `jme3.vulkan.demo.frames` | `0` (demo) | Automatically `stop()` after frame N; `VulkanSmokeTest` defaults to 30 |
| `jme3.vulkan.demo.validation` | `false` | Validation layer switch for demos (equivalent to `setGraphicsDebug(true)`) |

The unified read entry point is in `VulkanRuntimeOptions`; properties can also be given as environment variables with the same
name (`.` → `_`, uppercase). Boolean values accept `false` / `0` / `off` / `no` as false.

### 34.3 Validation layer behavior (since v3.10.0-beta3.0)

- Validation enabled but layer unavailable → **unconditional warning** (older versions only printed under
  `VkDebugFlags.VK_CONTEXT_INIT_LOG`, i.e. effectively silent)
- `requireValidation=true` → throws `IllegalStateException` outright, so CI cannot pass with
  unvalidated paths

### 34.4 VkPipelineCache persistence and cleanup rules

The pipeline cache is created by `VkContext` (executed immediately after device creation, before any pipeline);
persistence of the driver blob is delegated to `VulkanPipelineCacheStore`:

```
VkPhysicalDeviceProperties.pipelineCacheUUID
  └─ VulkanPipelineCacheStore.open(vendorId, deviceId, uuid)
       ├─ load()   → validate header → byte[] → vkCreatePipelineCache(pInitialData)
       └─ save(blob) ← vkGetPipelineCacheData()  ← on exit (destroy)
```

Cleanup rules (corresponding to the constants and branches in the implementation):

| Rule | Implementation |
|---|---|
| Directory | Windows `%LOCALAPPDATA%\jme3-vulkan`; Linux `$XDG_CACHE_HOME/jme3-vulkan` or `~/.cache/jme3-vulkan`; macOS `~/Library/Caches/jme3-vulkan` (overridable with `jme3.vulkan.pipelineCacheDir`, resolved uniformly by `VulkanCacheDirectory`; shader caches live in the `adapter/` and `spv/` subdirectories under it) |
| File name | `pipeline-v1-<vendorId>-<deviceId>-<pipelineCacheUUID>.bin` — changing GPU/driver naturally means another file |
| Load validation | Header `headerSize >= 32`, `headerVersion == 1`, `vendorID`/`deviceID`/`pipelineCacheUUID` matching the current device; any mismatch → delete that file and continue with a cold start |
| Corruption fallback | Read exception, `vkCreatePipelineCache` returning non-`VK_SUCCESS` (e.g. `VK_ERROR_INCOMPATIBLE_DRIVER`) → warning + run without cache |
| Write method | Write `<file>.tmp-<pid>` first, then `force(true)` and overwrite with `ATOMIC_MOVE`; a crash leaves at most one tmp file |
| Size limit | `jme3.vulkan.pipelineCacheMaxMb` (default 32 MB); if exceeded, **discard and delete** the old blob (blobs cannot be truncated) |
| Retention count | Keep only the latest 2 UUID blobs for the same `(vendorId, deviceId)`; the rest are deleted by modification time |
| Concurrency | `<file>.lock` + `FileChannel.tryLock()`; a process that cannot get the lock only reads, never writes (`gpuSmoke` starts several JVMs serially, and other build tasks may run in parallel) |
| Disable switch | `jme3.vulkan.pipelineCache=false` |

**It only saves driver-side compilation, not our GLSL adaptation**: each step of `VulkanShaderAdapter` —
glslang (OpenGL 4.5) → SPIRV-Cross → glslang (Vulkan 1.2) — runs inside this process and is
unaffected by `VkPipelineCache`. With `-Djme3.vulkan.stats=true` you can see
`pipelines.createTime` and `shaders.compileTime` separately — the latter is usually the bulk of a cold start.

### 34.5 Runtime stats

`-Djme3.vulkan.stats=true` prints the following on exit:

```
[stats] pipelines: create=N, inProcessHits=M, createTime=X ms
[stats] shaders: compile=N, compileTime=Y ms, spvCacheHits=K
[stats] vkPipelineCache: loaded=A B, saved=B B
[stats] runtime: init=I ms, firstFrame=F ms
[stats] gpu: frameTime=F ms
[stats] frame: n=..., images=..., total=..., wait=..., acquire=..., record=..., submit=..., present=..., build=...
[stats] glslAdapter: runs=R, time=T ms, diskHits=H
[stats] descriptors: sets=..., materialSets=..., materialWrites=..., poolGrow=...
[stats] draws: total=..., uboBytes=...
[stats] meshUpload: vboCreate=..., vboDestroy=..., bytes=..., indexUploads=..., fullRebuild=..., bufferWrites=...
[stats] pipelineResolve: hit=..., miss=..., hitRate=...%, emptyMeshSkipped=...
[stats] reflection: hit=..., miss=...; layouts: hit=..., miss=...
[stats] cachePressure: materialEntryOverflow=..., samplerBindingOverflow=...
[stats] instanceMerge: eligibleRuns=..., eligibleDraws=..., totalDraws=..., share=...% (count only, not time)
[stats] mergeExec: groups=..., absorbedDraws=..., netVulkanDrawsReduced=..., rangeFallback=...
[stats] dropped: uboOverflow=0, queueFull=0, copiesFull=0, releaseFailures=0
```

The counters all live in `VulkanRuntimeStats`; the accumulation points are `VulkanPipelineManager` (pipelines),
`VulkanShaders` (compilation/SPIR-V hits), `ShaderAdapterDiskCache` (adaptation time/hits),
`VulkanFrameDescriptors`/`VulkanMaterialDescriptors` (descriptor sets),
`DrawExecutor` (draw calls / merging), `VulkanDescriptors` (UBO bytes),
`VulkanMeshManager`/`VkResourceFactory` (mesh upload), `VulkanDeferredReleaseQueue` (failure counts);
`firstFrame` is recorded by `VulkanRuntime.renderFrame()` after the first frame.

`gpuSmoke` greps the `[stats] dropped:` line; any non-zero count fails the run.

---

## 35. Compatibility Matrix

### 35.1 Verified (45 demos × 60 frames, validation layers forced on, 0 errors)

| Area | Coverage |
|---|---|
| Standard application | **`SimpleApplication` started directly** (`VulkanHelloTest`, no rendering code on the application side; includes the default Stats/FlyCam AppStates) |
| Context lifecycle | **Renderer identity unchanged after restart** (`VulkanContextRestartTest`); **renderArea follows the real swapchain size on resize** (`VulkanContextResizeTest`) |
| Standard materials | Unshaded / Lighting / PBR / PBR+IBL / Sky / ShaderNodes |
| Render targets | MRT, offscreen MSAA (resolve), **main window MSAA**, depth-only shadow maps, RTT, `copyFrameBuffer`/`readFrameBuffer` |
| State | All blend modes, depth, polygon offset, stencil, wireframe/line width, color write |
| Textures | 2D/Cube/3D/2DArray, mip generation, BC/float/integer formats, shadow compare, anisotropic filtering, **DDS/DXT1**, **sampler array**, **dynamic updates (in-place re-upload / Image swap)** |
| Vertices | Interleaved, normalized Byte/Short/Int, Half/Double, instancing, **particle quads (vertices+indices updated every frame)**, **terrain LOD whole index replacement** |
| Post-processing | **BloomFilter (multi-pass offscreen)**, **WaterFilter (reflection/refraction + depth texture)**, `FilterPostProcessor` |
| Deferred rendering | **G-buffer MRT + depth sampling + fullscreen composition** (`VulkanDeferredTest`, see §35.6) |
| Terrain | `TerrainQuad` multi-LOD + `Terrain.j3md` splatting (`VulkanTerrainTest`, asserts that LOD indices are really re-uploaded) |
| Offscreen readback | **`readFrameBuffer` immediately after rendering an offscreen viewport** (`VulkanOffscreenReadbackTest`, changes color every frame to detect "reading the previous frame") |
| cube/array RT | **Render 6 faces of an empty `TextureCubeMap` + read back per face** (`VulkanCubeMapRtTest`, reusing the same `FrameBuffer`) |
| GPU timing | `VkQueryPool` timestamps (`GpuTaskProfiler`): whole-frame + **per profiler task** timing; `VulkanPerStepGpuTimerTest` asserts that heavy/light steps have different, ordered values |
| Regression probes | `VulkanMaterialCacheProbeTest` (material cache key regression exits 1), `VulkanParityTest` (per-pixel checksum/compare) |
| Others | Application UBOs, five-stage pipeline, SDL3 window/resize/DPI/fullscreen |

### 35.2 Limited

| Capability | Current state |
|---|---|
| Main window MSAA | **Supported** (see §35.5): with `AppSettings.setSamples(N)` the default pass renders to multisample attachments and resolves into the swapchain image |
| Compute shader | jME 3.10.0-beta3's `Shader.ShaderType` has no `Compute`; only the low-level `VulkanRuntime` API is available |
| Sampler array | **Supported** (see §35.4): reflection reads `descriptorCount=N`, element 0 binds the material texture, the rest are filled with a white placeholder texture; jME has no API to "set a texture per element" |
| Floating-point color attachment | `Caps.FloatColorBuffer*` is not declared (formats are mapped, but the FBO path is unverified) |
| Deferred rendering | **Mechanism verified** (see §35.6): backend capabilities are all in place, but the engine's own `GBuf.j3md`/`DeferredLightingFilter` no longer exist in 3.10.0-beta3, so you need to supply your own filter or matdef |
| Terrain | **Supported** (see §35.1): `TerrainQuad` multi-LOD + `Terrain.j3md` splatting, `VulkanTerrainTest` is part of `gpuSmoke` |
| GPU timing | **Supported (per-task)**: `GpuTaskProfiler` uses `VkQueryPool` timestamps and declares `Caps.GpuTimerQuery`; when a `draw` is enqueued it carries the current `taskId`, and at record time timestamps are written before/after the first/last draw, so nested steps naturally overlap |
| Point sprite | **Not supported, but with a clear diagnostic** (see §35.2.1): the `POINT_SPRITE` + `gl_PointCoord` combination throws `UnsupportedOperationException`, with the shader name and alternatives in the message |

### 35.2.1 Point sprites (B3)

The `PointSprite` parameter of `Particle.j3md` injects `#define POINT_SPRITE 1`, after which
`Particle.frag` samples `gl_PointCoord`. SPIR-V has no such builtin, and Vulkan has no
"point size specified by the API, in-point coordinates read in the fragment shader" semantics either.

Handling: `ShaderSourceExtractor.checkPointSprites()` checks — **before** the source is handed to glslang —
for "defines contain `POINT_SPRITE` and the source contains `gl_PointCoord`", and on a hit throws
`UnsupportedOperationException`, with a message containing:

- The technique name (`Shader.ShaderSource.getName()`, e.g. `ParticleSprite`)
- The reason (`gl_PointCoord` has no SPIR-V equivalent builtin)
- Three viable alternatives: quad/billboard particles with `PointSprite=false`, the `Glow` technique (which does not sample
  `gl_PointCoord`), or switching to the OpenGL backend

Only the combination where "the define really exists" is judged, so ordinary particle materials (where the
`#ifdef POINT_SPRITE` branch is inactive) are unaffected; `PointSpriteGuardTest` covers both directions.

### 35.3 Not supported

| Capability | Reason |
|---|---|
| `Canvas` / `OffscreenSurface` contexts | Only `Display` is implemented (the SDL window handle is not an HWND) |
| MSAA + cube/array render targets | MSAA internal color/depth attachments are fixed to 2D, and `vkCmdResolveImage` only writes layer 0; MSAA is only used for 2D FBOs |
| "Synchronous" readback of the main framebuffer | `readFrameBuffer(null)` still reads the most recently submitted swapchain image; only a pending queue that is **entirely offscreen targets** is force-submitted before readback (see §21.5) |
| Multi-threaded command recording / bindless | Not implemented, and currently no plans |

### 35.4 Sampler array (B2)

The full path for `uniform sampler2D m_Tex[4]`:

| Stage | Implementation |
|---|---|
| Reflection | `SpirvStageParser` reads the length with `spvc_type_get_num_array_dimensions` / `spvc_type_get_array_dimension` and writes it into `DescriptorBinding.descriptorCount` (image dimension read from the base type) |
| Layout | `VkPipelineLayoutSignature.BindingSig` carries `descriptorCount` (participates in the layout cache key), and `PipelineLayoutFactory` uses it to fill in `descriptorCount(N)` |
| Binding plan | `BindingPlanBuilder` → `BindingPlanEntry.descriptorCount` |
| Write | For `count > 1`, `PlanDrivenSetResolver` goes through `VulkanDescriptors.writeSampledImageArray` (`dstArrayElement=0`, `descriptorCount=N`): element 0 = material texture, elements 1..N-1 = white textures matching the view type, keeping the whole descriptor group valid |
| Verification | `SamplerArrayReflectionTest` (4 CPU cases, including the adapter preserving `[4]` and signature distinction) + `VulkanSamplerArrayTest` (GPU, in the `gpuSmoke` list, zero validation layer errors) |

> Limitation: jME's `MatParam` can only hold one `Texture`, so only element 0 can be set by the material;
> the remaining elements are fixed to white. If per-element binding is needed in the future, the texture slot mapping of `DrawCmd` must be extended.

### 35.5 Main window MSAA (B1)

With `AppSettings.setSamples(N)` the main window also goes multisampled, rather than only offscreen FBOs:

| Stage | Implementation |
|---|---|
| Sample count decision | `VulkanRuntimeLifecycle.resolveMainSamples()`: `min(settings.getSamples(), device limit, 8)`, rounded down to a power of 2; `s.mainSampleCount` |
| Pipeline | `refreshDefaultPassKey()` writes the sample count into `PassKey.samples` (`VK_SAMPLE_COUNT_*`), and the pipeline takes effect with `rasterizationSamples` |
| Attachments | `VulkanRuntimeFacade.getOrCreateMainMsaaColor/Depth()` cache multisample attachments per **frame slot** (recreated when swapchain size/sample count change); the color format is the swapchain format, depth uses `depthFormat` |
| Rendering | `DefaultFrameRecorder.beginPass` points the color/depth attachments at the MSAA textures when `pass.target == null && samples > 1` |
| resolve | `endPass` → `resolveToSwapchain`: MSAA color `COLOR_ATTACHMENT→TRANSFER_SRC`, swapchain image `COLOR_ATTACHMENT→TRANSFER_DST`, `vkCmdResolveImage`, then both return to `COLOR_ATTACHMENT`, and `recordFrame` switches to `PRESENT_SRC` |
| Caps | `VulkanCaps.populate(..., mainSampleCount)` declares `Caps.Multisample` only when `> 1` |
| Verification | `VulkanCapsTest` (conditional declaration for 1 vs 4) + `VulkanMainMsaaTest` (`setSamples(4)`, in the `gpuSmoke` list, zero validation layer errors) |

When no MSAA is requested (`samples <= 1`) the original path is used: render directly into the swapchain image, no resolve,
and `Caps.Multisample` is not declared. The depth attachment is not resolved (consistent with offscreen MSAA).

### 35.6 Deferred rendering

Status in 3.10.0-beta3: `Common/MatDefs/Light/Deferred.j3md` (whose header says "Don't use this")
and `GBuf.vert/frag` still exist, but **`GBuf.j3md` is missing** and **`DeferredLightingFilter` has been removed**,
so the stock API cannot drive a deferred pipeline.

`VulkanDeferredTest` therefore builds an equivalent pipeline with test-only matdefs, verifying the four things the backend must provide:

| Stage | Implementation |
|---|---|
| G-buffer writes | `TestJ3md/DeferredGBuf.j3md`: `inPosition/inNormal/inTexCoord/inColor` → **MRT** of `outAlbedo`(loc 0) + `outNormal`(loc 1); albedo comes from vertex color, avoiding dependence on an extra UBO |
| Depth | `FrameBuffer.setDepthTexture(Depth24)`; after the pass finishes `DefaultFrameRecorder` switches it back to `SHADER_READ_ONLY` for sampling |
| Composition | `TestJ3md/DeferredShade.j3md`: GUI orthographic camera + fullscreen Quad, `set 1` binds 3 samplers (`AlbedoBuffer`/`NormalBuffer`/`DepthBuffer`), uses the G-buffer normal for directional light `N·L`, and depth for distance fog |
| Ordering | `createPreView` renders the G-buffer → `createPostView` composes; both passes switch targets through `PassKey`/`DrawQueue.RenderPass` |

Verification: in `gpuSmoke`, `VulkanDeferredTest` runs with `frames=60 + validation` and zero validation layer errors;
with `-Djme3.vulkan.stats=true` you can see about 4.4 draws per frame (3 G-buffer geometries + 1 composition),
proving both passes are really recorded into the command buffer.

> This is not proof that "the engine's deferred is directly usable" — restoring the official deferred pipeline requires upstream to bring back
> `GBuf.j3md` and `DeferredLightingFilter`, or this repository to provide a filter implementation.

### 35.7 Performance baseline (phase 4 · C)

Three typical scenarios, 300 frames each, `-Djme3.vulkan.stats=true` (RTX 3070 Ti, 1280×720):

| Scene | pipelines (create/hits) | draws/frame | descriptor sets/frame | uboBytes/frame | GPU frame time |
|---|---|---|---|---|---|
| `VulkanStockPbrTest` | 3 / 4211 | 11.0 | 4.0 | 8.5 KB | ~0.05 ms |
| `VulkanFilterTest` (Bloom and other post-processing) | 14 / 7812 | 17.1 | **16.1** | 8.7 KB | 0.53 ms |
| `VulkanShadowTest` | 3 / 1803 | 4.0 | 3.0 | 3.1 KB | 0.05 ms |
| `VulkanTerrainTest` | 1 / 1504 | 4.0 | 2.0 | 1.0 KB | 0.09 ms |

Conclusion:

- **No additional UBO bucketing/sorting optimization is needed**. The opaque queue is already sorted by `(pipelineHash, materialHash)`
  (`DrawQueue.precomputeAndSort`), and each draw's UBO is a contiguous slice bump-allocated per frame;
  the highest, `VulkanFilterTest`, has 16 descriptor sets per frame, mainly from post-processing ping-pong input textures
  (each pass's texture combination differs, so the cache cannot hit), while GPU frame time is only 0.53 ms — descriptor allocation
  is not on the critical path.
- app-UBO descriptor caching yields no benefit either (`VulkanUboTest` is 602 sets / 301 draws both before and after).
- What is really worth doing is the **startup phase** (shader adaptation/compilation), already solved in phase 2 with a two-level disk cache:
  warm start `firstFrame` is 1073 ms, of which only ~480 ms of device/swapchain initialization remains on the backend side.

**Phase 5 addendum (RTS 800 draws/frame scenario)**: the demos above have only 4~17 draws per frame, so
per-draw cost is invisible. The RTS measurement (1920×1080, vsync off, 800 draws/frame, GPU only 0.21 ms)
exposed the real bottleneck — **per-draw CPU submission**:

| Item | Before fix | Note |
|---|---|---|
| Vulkan autostart fps | 402 (frame time 2.45 ms) | GPU only 0.21 ms, 90% is CPU |
| OpenGL 4.5 same scene | 1222 (0.82 ms) | The backend itself accounts for only 7% of Java samples |
| JFR `DrawCmdBuilder.build` | 39% inclusive | The static cache never hits because `mesh == cachedMesh` |
| `VkPipelineKey` construction + hashing | 11% | Rebuilds the key + two `int[16]` per draw |
| pipeline-related HashMap lookups | 6.8% | 5 times per draw |

The fix is the material / pipeline variant two-level cache of §6.5: `pipelineResolve` hit rate went from ~50% to
**100.00%** (only 39 cold-start misses in the whole session), RTS autostart fps 402 → **560~640**,
frame time 2.45 ms → 1.55~1.78 ms, GPU frame time still only 0.25~0.31 ms.

After the fix, almost all remaining Java CPU is in the jME core (`TempVars.clear` 9%,
`Matrix4f.equals` in `Uniform.setValue` 7%, `String.hashCode` in `TechniqueDef.getShaderParamDefineId`
and `ListMap.get` 8%, `Material.updateRenderState` 4%); only
`meshLayoutSignature` 3.5% / `getOrCreateMeshGpu` 3.2% / `packUboForDraw` 2.6% remain in the backend itself. That is to say, **pushing further down requires reducing the draw count**.

**Phase 6: empty meshes (atlas pages unused by BitmapText)**. RTS's `-Drts.debug.renderStats`
shows that every HUD label is **16 `BitmapTextPage`** geometries (one per font atlas page),
of which 15 pages have no glyphs and `vertexCount == 0`, yet each still takes a full submission every frame. After
discarding such meshes early in `VKRenderer.renderMesh`:

| Item | Before optimization | After optimization |
|---|---|---|
| draws/frame | 806 (profiler on) / ~390 (profiler off) | **65** |
| Vulkan autostart fps | 650 (profiler off) | **1555** |

`DetailedProfilerState` left permanently on also costs 0.4~0.6 ms/frame by itself (GUI geometries 384 → 797), so
RTS now disables it by default and enables it with `-Drts.debug.profiler=true` or the console `/Profiler 1`.

**Phase 7: five-segment frame closing timing (0.0.10)**. `-Djme3.vulkan.stats=true` now prints
the five CPU-side segments in `VulkanFrameDriver.renderOneFrame` (whole-session averages):

```
[stats] frame: n=36437, images=2, total=0.243 ms,
               wait=0.002, acquire=0.009, record=0.090, submit=0.024, present=0.117
```

Conclusion for RTS auto-start (65 draws, GPU 0.12 ms, frame 0.45 ms):

| Segment | Time | Conclusion |
|---|---|---|
| `wait` (waiting for the frame fence) | 0.002 ms | The CPU is not held back by the GPU at all |
| `acquire` (acquire image + wait fence) | 0.009 ms | The cost of host-side synchronous acquire is negligible |
| `record` (recording 65 draws) | **0.090 ms** | 1.4 µs/draw, the only item still compressible through code changes |
| `submit` | 0.024 ms | Normal |
| `present` | **0.117 ms** | Accounts for half of frame closing |

**`present` is unrelated to swapchain depth**: raising `minImageCount` from 2 to 3 (`images=2 → 3`)
made present go from 0.117 to 0.134 ms instead, while `wait` was still only 0.002 ms. That is to say this 0.12 ms
is the fixed cost of the Windows windowed present path (driver/DWM), not "the image being held by the compositor".
So **do not** invest further in "more frames in flight / asynchronous acquire" — `wait+acquire` together
is only 11 µs, and the upper bound of that path is right there; the only thing that can be compressed is `record`.


---

## 36. Documentation and Code Consistency

`.\gradlew docCheck` walks all class names under `src/main/java` and asserts that they all appear in this document
(currently **132** classes; `com.jme3.util.vulkan.IOUtils` is the only exempt internal utility).
Forgetting to document a new subsystem makes this task go red, preventing the documentation from rotting again.

```powershell
.\gradlew docCheck            # List classes not written into the document
.\gradlew docCheck -PdocCheckVerbose=true
```

Use it together with `.\gradlew gpuSmoke`: the former guarantees "what the document mentions exists", the latter guarantees
"what the document says can run really runs".

---

## 37. Layer 3: per-object instance array merging (autoInstance, off by default)

opt-in (`-Djme3.vulkan.autoInstance=true`). Once enabled, the union block is emitted by the normalizer as
`layout(std140, set=0, binding=0) readonly buffer VkPerDrawInst { VkPerDrawInstData
vkInstData[]; }`, members are addressed via `#define name vkInstData[VkInstIdx].name` (the macro must come after
the block declaration), and the block-tail `_vkInstPad[N]` (std140 float[N]: alignment 16, stride 16) raises
the ArrayStride to the CPU-side 256B slice. Gating goes through the `#define VULKAN_INSTANCE_SSBO` defines/source-text channel
(spike Q2 prohibition: normalize() branches only on its own input text; disk key = pre-adaptation text + budget + variant
version). The FS instance index comes through the `flat int vkInstanceIndex` varying (the VS writes `gl_InstanceIndex`,
injected by the void-main prologue; the FS reading the builtin directly is rejected as dead by glslang/VUID, and the `gl_PrimitiveID` shortcut was rejected
because it couples the optional geometryShader feature — both pinned by `ShaderPipelineTest` cases). Pipelines containing TCS/TES/GS
are never injected.

**Bit-exactness argument (basis for diff=0)**: the instance slots are the same batch of floats copied byte by byte (each member's
`dc.uboData` is packed per the variant layout, with the same origin and the same values as the per-draw path); the shader is still "the same mat4 × the
same vec4", with no added/reordered floating-point operations ⇒ clip coordinates are bit-identical. **Rejected**: the
`viewProj*(world*pos)` reordering in Instancing.glsllib (different associativity ⇒ sub-pixel differences). Measured evidence: the pixel checksums of the merge arm
and the non-merged arm in the shared-Mesh probe are bit-identical (a98b323f06b8fd53, groups=183); gpuSmoke is 45/45 with validation layers
and `debug.autoInstanceVerify` all passing; parity diff=0 with it on and off.

**Merge decision = `AutoInstanceMergeRule` (pure CPU, 14 predicates, fully covered by unit tests)**: opaque,
depthFunc∈{Less,LessOrEqual}, same `pipelineKey`/`materialBatchKey`/`VkMeshGpu` identity,
material-level range byte-identical (per-object and `_vkInstPad` exempt), identical viewport/scissor/depthRange/
polygonOffset/lineWidth/wireframe, no application-level UBO/SSBO/image, no TCS/TES/GS, no
instanceData and `instanceCount==1`, no POINT_SPRITE, `run≥3` and ≤ min(cap,
`INSTANCE_VIEW_BYTES`/stride), same `profileTaskId`, user VS does not reference
`gl_InstanceIndex/gl_InstanceID/gl_BaseInstance` (merging would change their values). A sampler set reaching the capacity of 32
rejects the whole group (lesson from C7b key width).

**Execution** (`DrawExecutor` merge branch, only when `SetBindingPlan.unionIsInstanceSsbo`):
one `allocPerDrawRange` reserves N slots contiguously (on failure ⇒ that group falls back to per-draw, counted as `rangeFallback`,
not entering the dropped gate), each member is written by `writePerDraw` at `base+k×stride`, one bind (dynamic offset =
base, descriptor {ring,0,1MiB} constant across runs ⇒ the frame-cache key needs no buffer/range dimension), one
`vkCmdDrawIndexed(ic, N)`; `profileBegin/End` take the run's first/last member. Two
assumptions once disproved by the validation layer (WHOLE_SIZE×dynamicOffset are mutually exclusive; a writable SSBO read by VS/FS needs the optional stores feature ⇒
`readonly`).

**Why it is off by default, and why Layer 3 is closed as a frame-time item** (C13 + Q4b final, 2026-11-29): predicate 5 is
`VkMeshGpu` identity, and jME's ownership model is "one Mesh per Geometry" — in unique-mesh scenes (the most common)
groups are always 0, and the SSBO variant only costs (alternating back-to-back in-band A/B measures ≈**+14%**; the +32% reported earlier in a single round was
cross-arm present drift distortion, re-measured and corrected under the new protocol). More critically, in the shared case: 5000 draws collapse into
5 vkCmds (1000×, `mergeExec` re-verified each round) for **frame median ≈0% improvement** — the bulk of the per-draw cost is in the
build segment (frontend traversal + DrawCmd construction + packing, 6.4–6.9ms), which execution-layer merging does not touch at all, and what the record segment
saves is only command dispatch + one bind. Scene-level pre-checks can only avoid the "tax", not create the already-disproved "gain", so no project;
a per-material opt-in API likewise not built. The feature stays opt-in (a validated
asset for submit-bound platforms/backends); if instancing is to deliver frame time, the only effective entry point is **frontend command-level batching** (skipping the per-Geometry
`Material.render`/`build`), scoped and reviewed separately. Data and protocol: alternating back-to-back in-band A/B (shared
tier 1000→5000 draw, three tiers, env-anchor calibrated).

---

## Appendix A: Texture Format Mapping Table

The mapping from jME3 `Image.Format` to Vulkan `VkFormat` (single implementation point: `VkFormats`):

| jME3 Format | Vulkan Format | Description |
|-------------|---------------|------|
| `RGBA8` | `VK_FORMAT_R8G8B8A8_UNORM` (sRGB: `_SRGB`) | Standard 32-bit RGBA |
| `RGB8` / `BGR8` / `ABGR8` / `ARGB8` | `VK_FORMAT_R8G8B8A8_UNORM` | Reordered/padded to RGBA8 on upload |
| `BGRA8` | `VK_FORMAT_B8G8R8A8_UNORM` | Used directly |
| `RGBA16F` | `VK_FORMAT_R16G16B16A16_SFLOAT` | Half-precision float |
| `RGBA32F` | `VK_FORMAT_R32G32B32A32_SFLOAT` | Full-precision float |
| `RGB111110F` | `VK_FORMAT_B10G11R11_UFLOAT_PACK32` | Packed float |
| `RGB9E5` | `VK_FORMAT_E5B9G9R9_UFLOAT_PACK32` | Shared exponent |
| `DXT1/3/5` | `VK_FORMAT_BC1/2/3_*_BLOCK` | Compressed, cannot be used as a render target |
| `RGTC1/2`, `BC6H`, `BC7` | `VK_FORMAT_BC4/5/6H/7_*` | Same as above |
| `Depth16` | `VK_FORMAT_D16_UNORM` | 16-bit depth |
| `Depth24` / `Depth24Stencil8` | `VK_FORMAT_D24_UNORM_S8_UINT` | Includes stencil bits |
| `Depth32F` | `VK_FORMAT_D32_SFLOAT` | 32-bit float depth |
| `Luminance8` | `VK_FORMAT_R8_UNORM` | Single-channel grayscale |
| `Luminance8Alpha8` | `VK_FORMAT_R8G8_UNORM` | Two-channel grayscale + Alpha |

> When `linearizeSrgbImages = true`, 8-bit color textures use the corresponding `_SRGB` variant.

---

## Appendix B: Vertex Attribute Location Mapping Table

**There is no fixed location table**: locations are declared by the shader itself; `VertexLayoutResolver` reads from
SPIR-V reflection the `location + name + components`, then maps them by name to jME3
`VertexBuffer.Type` (mapping rules see §12.7). The pipeline side only generates, according to the reflection result,
`VkVertexInputAttributeDescription`, so custom shaders can arrange locations arbitrarily.

| Component count | VkFormat |
|--------|----------|
| 1 | `VK_FORMAT_R32_SFLOAT` |
| 2 | `VK_FORMAT_R32G32_SFLOAT` |
| 3 | `VK_FORMAT_R32G32B32_SFLOAT` |
| 4 | `VK_FORMAT_R32G32B32A32_SFLOAT` |

> Vertex data is uniformly converted to tightly packed float32 in `VertexDataConverter`; attributes of `> vec4`
> (such as `mat4 inInstanceData`) are split into several consecutive vec4 attribute descriptions.
> Attributes not provided by the mesh use a constant binding with `stride = 0` (default `(0,0,0,1)`), satisfying
> Vulkan's rule that "every shader input location must have a description".

---

## Appendix C: Shader Variant System

### C.1 VkVariantKey

`VkVariantKey` controls the shader variant switches and affects the `#define` macros injected by the Shader Adapter:

```java
public final class VkVariantKey {
    public final boolean hasColorMap;   // whether there is a color map
    public final boolean hasColor;      // whether there are vertex colors
    public final boolean hasLightMap;   // whether there is a light map
}
```

### C.2 VkShaderKey

`VkShaderKey` is the unique identity of a shader combination, containing the shader hashes and the variant switches:

```java
public final class VkShaderKey {
    public final int vertHash;          // vertex shader GLSL hash
    public final int tescHash;          // TCS (0 = absent)
    public final int teseHash;          // TES (0 = absent)
    public final int geomHash;          // GS (0 = absent)
    public final int fragHash;          // fragment shader GLSL hash
    public final VkVariantKey variant;  // variant switches
}
```

### C.3 Variant Cache Strategy

Shaders with the same `(vertHash, tescHash, teseHash, geomHash, fragHash, variant)` combination are compiled only once,
and cached in `VulkanShaders.shaderCache` (key is `(stage << 32) ^ glsl.hashCode()`).

---

## Appendix D: Frame-Level Descriptor Pool Growth Strategy

### D.1 VulkanFrameDescriptors

`VulkanFrameDescriptors` manages the per-frame descriptor pool and supports automatic growth to cope with burst demand:

```
Initialization (one set per frame slot; maxSetsPerFrame = 16384, maxSamplers = maxSets*8):
  ├─ initialMaxSets = max(256, maxSets)
  ├─ initialMaxCombinedImageSamplers = max(512, maxCombinedImageSamplers)
  └─ Create the initial pool

allocSet(targetSetLayout):
  ├─ Try allocating starting from currentPoolIndex
  ├─ Current pool full → currentPoolIndex++ → try the next pool
  ├─ All pools full → growPools() → create a new pool (capacity doubled)
  └─ Allocate from the new pool

beginFrame():
  ├─ Retain the most recent MAX_POOL_RETAIN_COUNT (16) pools
  ├─ Destroy old pools beyond the retention count
  ├─ Reset all retained pools (vkResetDescriptorPool)
  └─ currentPoolIndex = 0
```

### D.2 Descriptor Pool Type Configuration

Each descriptor pool contains descriptors of the following types:

| Descriptor type | Count | Description |
|-----------|------|------|
| `UNIFORM_BUFFER_DYNAMIC` | max(maxSets*4, 4096) | Dynamic UBO |
| `COMBINED_IMAGE_SAMPLER` | max(maxCombinedImageSamplers, maxSets*8) | Texture sampler |
| `STORAGE_BUFFER` | max(maxSets, 512) | Storage buffer |
| `STORAGE_IMAGE` | max(maxSets, 512) | Storage image |
| `STORAGE_BUFFER_DYNAMIC` | max(maxSets*4, 4096) | autoInstance instance SSBO (§37) |

The lower bound of `maxSets` is clamped to 1024 (`VkDescriptorPoolCreateInfo.maxSets`).

---

## Appendix E: Key Interfaces

### VkCommandRecorder

```java
public interface VkCommandRecorder {
    void recordFrame(VkCommandBuffer cmd, int swapchainIndex,
                     int frameIndex, VulkanFrameInfo frame);
}
```

Command recording interface, implemented by `VKRenderer` and `DefaultFrameRecorder`.

### VulkanFrameInfo

Frame information wrapper object, containing:
- `vk`: VkContext reference (Vulkan core object)
- `runtime`: VulkanRuntime reference
- `swapchain`: VulkanSwapchain reference
- `pipeline`: VulkanPipeline reference (graphics pipeline)
- `descriptors`: VulkanDescriptors reference (Per-Draw UBO management)
- `width` / `height`: current framebuffer dimensions
- `clearColor`: clear color

---

## Appendix F: Error Handling Strategy

| Scenario | Handling |
|------|----------|
| Vulkan API call failure | Throw RuntimeException, including the error code |
| Shader compilation failure | Shaderc error → log at SEVERE |
| SPIR-V reflection failure | Degrade to returning an empty result (fallback) |
| Swapchain out of date | Return NEEDS_SWAPCHAIN_RECREATE → recreate |
| Resource invalidation | Notify the backend through the Runtime's invalidate method |
| cleanup re-entry | AtomicBoolean re-entry protection |

---

## Appendix G: VulkanFrameInfo Structure

`VulkanFrameInfo` wraps all the context references required for rendering a single frame:

```java
public final class VulkanFrameInfo {
    public final VkContext vk;                    // Vulkan core object
    public final VulkanRuntime runtime;           // runtime main controller
    public final VulkanSwapchain swapchain;       // swapchain
    public final VulkanPipeline pipeline;         // graphics pipeline
    public final VulkanDescriptors descriptors;   // Per-Draw UBO manager
    public final int width;                       // framebuffer width
    public final int height;                      // framebuffer height
    public final ColorRGBA clearColor;            // clear color
}
```

This object is built at the start of each frame by `VulkanRuntimeFrameLoop` and passed to `VulkanFrameDriver.renderOneFrame()` and `VkCommandRecorder.recordFrame()`.

---

## Appendix H: Thread Model

### H.1 Single-Threaded Rendering Model

The Vulkan backend adopts a **single-threaded rendering** model; all Vulkan API calls are executed on the main thread:

```
[Main thread]
  ├─ SDL event polling (pollSdlEvents)
  ├─ jME3 scene update (listener.update)
  ├─ Vulkan rendering (runtime.renderFrame)
  │   ├─ Frame sync wait (WaitForFence)
  │   ├─ Command recording (recordFrame)
  │   ├─ Command submission (QueueSubmit)
  │   └─ Presentation (QueuePresent)
  └─ Frame rate sync (FrameLimiter.sync)
```

### H.2 CPU-GPU Parallelism

Although rendering commands are recorded and submitted on a single thread, CPU-GPU parallelism is achieved through frame slot rotation:

```
Timeline:
  ──────────────────────────────────────────────→
  CPU:  [record frame 0] [record frame 1] [record frame 0] [record frame 1] ...
  GPU:           [execute frame 0] [execute frame 1] [execute frame 0] ...
```

### H.3 Synchronization Points

| Sync point | Mechanism | Description |
|--------|------|------|
| CPU waits for frame slot | `vkWaitForFences(inFlightFence)` | Ensure the previous frame in the same slot has completed |
| CPU waits for image acquisition | `vkWaitForFences(acquireFence)` | Host-side synchronous wait for `vkAcquireNextImageKHR` |
| CPU waits for image reuse | `vkWaitForFences(imagesInFlight)` | Ensure the previous frame using that image has completed |
| CPU ← GPU present complete | `renderFinishedSemaphore` | Signaled on submit, waited on at Present |
| GPU timestamp collection | After the frame slot fence | `readFrameTimestamps` only reads slots that have already been submitted |
| Resource transfer | `vkWaitForFences(transferFence)` | Block until the Staging transfer completes |
| Framebuffer readback | `vkDeviceWaitIdle` | Force synchronization before flushing the offscreen-only queue |

### H.4 Thread-Safety Markers

| Field/operation | Thread-safety mechanism | Description |
|-----------|------------|------|
| `reshapeRequested` | `AtomicBoolean` | Window resize flag (can be set from the event thread) |
| `cleaningUp` | `AtomicBoolean` | Cleanup re-entry protection |
| `mainFbSrgb` | `volatile` | sRGB switch (can be toggled dynamically at runtime) |
| `linearizeSrgbImages` | `volatile` | Texture linearization switch |
| `defaultAnisotropicFilter` | `volatile` | Anisotropic filtering level |

---

## Appendix I: Performance Optimization Highlights

1. **Pipeline cache**: Draws with the same state reuse VkPipeline, avoiding repeated compilation
2. **Shader cache**: The same GLSL source reuses VkShaderModule
3. **Descriptor cache**: FrameSetCache reduces DescriptorSet allocation and writes
4. **Material descriptor cache**: VulkanMaterialManager caches descriptor sets by material hash
5. **Draw sorting**: Opaque objects are sorted by material, reducing state switches
6. **VMA pooling**: Memory blocks are allocated from pools, reducing vkAllocateMemory calls
7. **Persistent mapping**: UBOs use VMA persistently mapped pointers, avoiding repeated map/unmap
8. **Frame slot rotation**: CPU-GPU parallelism, avoiding the CPU waiting for the GPU
9. **Deferred release**: Release resources in batches, reducing destruction overhead
10. **Dynamic Rendering**: No RenderPass object needed, reducing API calls
11. **Batched transfer**: `beginTransferBatch()` merges multiple texture uploads into a single submission
12. **Descriptor pool growth**: VulkanFrameDescriptors grows automatically, avoiding frequent rebuilds
13. **SPIR-V reflection cache**: VkReflectionManager caches reflection results, avoiding repeated parsing
14. **O(1) access to high-frequency variables**: VkUboLayout caches the g_Resolution/g_Time offsets
15. **Frame-level stats reset**: VulkanRuntimeStats.beginFrame() resets the instantaneous counters
16. **State cache optimization**: ViewportScissorState and DrawExecutor internally cache the last bound state
17. **Sparse binding window splitting**: SparseSetBinder splits consecutive Set indices into multiple windows and binds them one by one
18. **Empty mesh skip**: `VKRenderer.renderMesh` discards meshes with `vertexCount == 0` before building the `DrawCmd` (unused `BitmapText` atlas pages); the RTS measurement reduced 806 draw/frame to 65
19. **Material / pipeline variant two-level cache**: `DrawCmdBuilder` caches material resolution results by a four-dimensional material key, and caches resolved pipeline / uboLayout / bindingPlan by value signature (§6.5)
20. **Two-level disk cache**: Adaptation results + final SPIR-V are persisted to disk; cold-start init→first frame −54% (§30.3.1)
21. **VkPipelineCache persistence**: Reuse of the driver-side pipeline cache, automatically invalidated when the GPU/driver changes (§34.4)
22. **Dynamic mesh ring slot**: Both `updateData` and whole-buffer replacement only do memCopy, with no VMA creation in steady state (§15.5)
23. **Per-draw fast path**: Binding result identity reuse + `UboPackPlan`, 1000-draw frame time −30% (§14.2c)
24. **union UBO trimming**: Unreferenced members are culled; Unshaded per-draw slice 512B → 256B (§14.2d)
25. **Main window MSAA attachment cached per frame slot**: Rebuilt only when the size/sample count changes (§35.5)

---

## Appendix J: Viewport and Scissor Rectangle State Management (ViewportScissorState)

`ViewportScissorState` is an independent component extracted from `DrawExecutor`, responsible for state caching and coordinate conversion of the viewport and scissor rectangle.

### J.1 State Cache

It maintains the viewport/scissor rectangle state of the previous frame and issues Vulkan commands only when the state changes:

| Cache field | Type | Description |
|----------|------|------|
| `lastVpX/Y/W/H` | `int` | Previous viewport position and dimensions |
| `lastDepthStart/End` | `float` | Previous depth range |
| `lastScX/Y/W/H` | `int` | Previous scissor rectangle position and dimensions |

### J.2 Viewport Application (applyViewport)

```
applyViewport(cmd, frameStack, dc, fbW, fbH):
  ├─ Compare dc.vp* with the cache → skip vkCmdSetViewport() if identical
  ├─ Clamp bounds to within the framebuffer dimensions
  ├─ Y-axis flip: y = fbH - vy, height = -vh (the Vulkan viewport origin is at the bottom left)
  └─ vkCmdSetViewport(cmd, 0, vp)
```

### J.3 Scissor Rectangle Application (applyScissor)

```
applyScissor(cmd, frameStack, dc, fbW, fbH):
  ├─ clipEnabled=true → use dc.clipX/Y/W/H, with Y-axis flip
  ├─ clipEnabled=false → follow the viewport region
  ├─ Compare with the cache → skip vkCmdSetScissor() if identical
  └─ vkCmdSetScissor(cmd, 0, sc)
```

### J.4 Frame Reset

`reset()` is called at the start of each frame, setting all cached values to `Integer.MIN_VALUE` / `Float.NaN`,
forcing the next frame to re-issue the viewport and scissor rectangle commands.

---

## Appendix K: Sparse Descriptor Set Binder (SparseSetBinder)

`SparseSetBinder` handles non-consecutive descriptor set binding scenarios in Vulkan.

### K.1 Problem Background

Vulkan's `vkCmdBindDescriptorSets` requires the bound set indices to be consecutive. When `DescriptorBindResult`
contains non-consecutive set indices (such as set 0, 1, 3), it must be split into multiple consecutive windows.

### K.2 Window Splitting Algorithm

```
bindSparseDescriptorSets(cmd, stack, pipelineLayout, bindRes, ...):
  ├─ If setIndices is empty (consecutive binding):
  │   └─ Single vkCmdBindDescriptorSets(cmd, bindPoint, pipelineLayout, firstSet, sets, dynOffsets)
  │
  └─ If setIndices is non-empty (sparse binding):
      ├─ Split into windows by consecutive set index
      │   e.g. indices [0,1,3,4,5,7] → win0:[0,1] win1:[3,4,5] win2:[7]
      ├─ Allocate the corresponding number of dynamic offsets for each window
      └─ Call vkCmdBindDescriptorSets once per window
```

### K.3 Dynamic Offset Allocation

```
buildDynamicCountBySet(bindRes, pipelineSetCount):
  ├─ Iterate over dynamicOffsetSetIndices
  └─ Count for each set: dynCountBySet[setIndex]++
```

`SparseSetBinder` maintains a `dynCursor` pointer, slicing the corresponding dynamic offset subarray out of `bindRes.dynamicOffsets` in window order.

---

## Appendix L: Pipeline Layout Factory (PipelineLayoutFactory)

`PipelineLayoutFactory` is extracted from `VulkanPipelineManager` and is responsible for creating and caching
`VkDescriptorSetLayout` and `VkPipelineLayout`.

### L.1 Descriptor Set Layout Creation

```
getOrCreateDescriptorSetLayout(setIndex, bindings):
  ├─ Look up the cache by SetLayoutSignature (bindings list)
  ├─ Miss:
  │   ├─ Build VkDescriptorSetLayoutBinding[]:
  │   │   ├─ binding / descriptorType / descriptorCount=1 / stageFlags
  │   │   └─ Map the string to the VkDescriptorType enum via parseDescriptorType()
  │   ├─ vkCreateDescriptorSetLayout()
  │   └─ Store into descriptorSetLayoutCache
  └─ Return the cached/newly created layout handle
```

### L.2 Pipeline Layout Creation

```
createPipelineLayoutWithPushConstants(sig, setLayouts[]):
  ├─ Build VkPipelineLayoutCreateInfo
  ├─ If sig.pushConstants is non-empty:
  │   └─ Build VkPushConstantRange[]: offset/size/stageFlags
  └─ vkCreatePipelineLayout() → return handle
```

### L.3 Cache Key Design

**SetLayoutSignature**: composed of `List<BindingSig>`, deduplicated via `equals/hashCode`.
Sets with the same binding combination share the same `VkDescriptorSetLayout`.

**VkPipelineLayoutSignature**: composed of the binding information of all sets + the push constant ranges,
cached in `Map<VkPipelineLayoutSignature, Long>`.

### L.4 Destruction

```
destroy():
  ├─ Destroy all cached VkPipelineLayout (deduplicated via HashSet)
  ├─ layoutCache.clear()
  ├─ Destroy all cached VkDescriptorSetLayout
  └─ descriptorSetLayoutCache.clear()
```

---

## Appendix M: Binding Plan Builder (BindingPlanBuilder)

`BindingPlanBuilder` is extracted from `VulkanPipelineManager` and builds two binding plans based on the SPIR-V reflection result.

### M.1 ParamBindingPlan Construction

```
buildParamBindingPlan(VkReflectionResult rr):
  ├─ Iterate over descriptorBindings:
  │   ├─ COMBINED_IMAGE_SAMPLER:
  │   │   ├─ Record setTextureSlot(set, slot) (smallest binding takes priority)
  │   │   └─ Normalized name → samplerByName mapping
  │   └─ UNIFORM_BUFFER:
  │       └─ Record setUboSlot(set, slot) (smallest binding takes priority)
  └─ Return ParamBindingPlan
```

### M.2 PipelineDescriptorBindingPlan Construction

```
buildPipelineBindingPlan(VkReflectionResult rr):
  ├─ Group BindingPlanEntry by set (DescriptorKind.of(type) parsed once)
  ├─ Sort in ascending order by binding
  ├─ Determine CacheClass for each set (MATERIAL > PER_FRAME > NONE)
  └─ Collect all dynamic bindings → dynamicOrder
```

### M.3 Cache Level Determination

`chooseCacheClass(entries)`:

| Priority | Condition | CacheClass |
|--------|------|------------|
| 1 (highest) | Contains `DescriptorKind.SAMPLER` | MATERIAL |
| 2 | Contains dynamic / UBO / STORAGE_BUFFER / STORAGE_IMAGE | PER_FRAME |
| 3 | Empty Set / other | NONE |

The `PER_DRAW` enum bit is retained but is currently not produced by `chooseCacheClass`.

---

## Appendix N: Plan-Driven Set Resolver (PlanDrivenSetResolver)

### N.1 Architecture

`PlanDrivenSetResolver` is the core executor of the descriptor binding system, responsible for resolving textures/UBOs/SSBOs according to the binding plan and writing them into descriptor sets.

**Per-frame isolated cache design**:

```
PlanDrivenSetResolver
  ├─ materialCacheByFrame: Map<Integer, Map<MaterialSetKey, Long>>
  │   └─ Independent material cache Map for each frame slot (0/1)
  └─ frameCache: Map<Integer, Map<FrameSetKey, Long>>
      └─ Independent frame-level cache Map for each frame slot
```

**At the start of a frame (beginFrame)**:
1. Clear the old handles of the current frame (the underlying Pool is cleared by vkResetDescriptorPool)
2. Clean up stale redundant keys (keep the current frame and the previous frame, preventing memory leaks when `MAX_FRAMES_IN_FLIGHT` changes)

### N.2 Write Operations

```
resolveAndWriteSet(req, setPlan, setLayout):
  ├─ CacheClass.MATERIAL → look up materialCacheByFrame[frameIndex]
  │   └─ Hit → return the set handle directly
  └─ CacheClass.PER_FRAME → look up frameCache[frameIndex]
      └─ Hit → return the set handle directly

allocAndWrite(req, setPlan, setLayout):
  ├─ allocDescriptorSetByLayout(frameIndex, setLayout)
  └─ Write descriptors per BindingPlanEntry:
      ├─ COMBINED_IMAGE_SAMPLER → writeSamplerBinding()
      │   ├─ pickTexture(req, setIndex, binding) selects the texture
      │   └─ runtime.writeSingleImageToSet(set, binding, vkTex, sampler)
      ├─ UNIFORM_BUFFER → writeBufferBinding()
      │   └─ runtime.writeSingleBufferToSet(set, binding, handle, offset, range, dynamic)
      ├─ STORAGE_BUFFER → writeStorageBufferBinding()
      └─ STORAGE_IMAGE → writeStorageImageBinding()
```

### N.3 Texture Selection (pickTexture)

```
pickTexture(req, setIndex, bindingIndex):
  ├─ Iterate over DrawCmd.customImageTextures[]:
  │   └─ Match (set, binding) → return the corresponding Texture
  └─ If !useWhiteTex0 → return jmeTex0Snapshot
      └─ Otherwise → return null (triggers the fallback white texture)
```

### N.4 Cache Keys

**MaterialSetKey**: `{ setLayout, pipelineHash, views[], samplers[] }`
Deduplicated based on the texture view and sampler combination; the same material configuration hits the cache.

**FrameSetKey**: `{ frameIndex, setLayout, pipelineHash, objectId, extraTexId }`
If the Set contains only dynamic UBOs (no SSBO/STORAGE_IMAGE), then `objectId=0, extraTexId=0` achieves global sharing.

---
