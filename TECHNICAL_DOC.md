**简体中文** | [English](TECHNICAL_DOC_EN.md)

> **独立工程说明**：本项目是从 jMonkeyEngine 仓库中独立出来的独立 Gradle 工程，针对 jme3-core:3.10.0-beta3 构建，发布坐标为 `io.github.icyboxs:jme3-lwjgl3-vulkan`（二进制 jar，不发布源码）。窗口上下文实现为 `com.jme3.renderer.vulkan.window.VulkanContext`（旧类 `LwjglVulkanContext` 保留为 `@Deprecated` 别名）；`VulkanSystemDelegate`、`VulkanRuntimeOptions`、`VulkanBackend`、`VulkanLauncher` 均位于 `com.jme3.renderer.vulkan`；运行选项、属性开关和独立构建方式见 §34。

# Vulkan 渲染后端技术文档（jMonkeyEngine）

> **模块版本**: jMonkeyEngine Vulkan 后端 `0.0.5`（配套 jme3-core `3.10.0-beta3`、LWJGL `3.4.3`）  
> **API 级别**: Vulkan 1.2 (VK_API_VERSION_1_2) + `VK_KHR_dynamic_rendering`  
> **窗口系统**: SDL3（`lwjgl-sdl`）  
> **作者**: icyboxs  
> 
> 本文描述的是当前 `master` 分支的实现。测试基线与验证方式见 §29 / §35 / §36。

---

## 目录

1. [概述](#1-概述)
2. [模块依赖与构建](#2-模块依赖与构建)
3. [整体架构](#3-整体架构)
4. [VulkanRuntime 组件拆分](#4-vulkanruntime-组件拆分)
5. [包结构与类职责](#5-包结构与类职责)
6. [核心渲染管线流程](#6-核心渲染管线流程)
7. [Vulkan 上下文与设备初始化](#7-vulkan-上下文与设备初始化)
8. [交换链管理](#8-交换链管理)
9. [帧循环与同步机制](#9-帧循环与同步机制)
10. [命令缓冲管理](#10-命令缓冲管理)
11. [着色器编译与 SPIR-V 反射](#11-着色器编译与-spir-v-反射)
12. [管线状态管理](#12-管线状态管理)
13. [描述符绑定系统](#13-描述符绑定系统)
14. [UBO 系统与 Uniform 数据传递](#14-ubo-系统与-uniform-数据传递)
15. [资源管理系统](#15-资源管理系统)
16. [材质系统](#16-材质系统)
17. [采样器管理](#17-采样器管理)
18. [绘制命令队列与排序](#18-绘制命令队列与排序)
19. [前端状态追踪器](#19-前端状态追踪器)
20. [输入系统 (SDL3)](#20-输入系统-sdl3)
21. [帧缓冲与离屏渲染](#21-帧缓冲与离屏渲染)
22. [全屏通道 (Fullscreen Pass)](#22-全屏通道-fullscreen-pass)
23. [计算着色器支持](#23-计算着色器支持)
24. [sRGB 与 Gamma 校正](#24-srgb-与-gamma-校正)
25. [延迟释放队列](#25-延迟释放队列)
26. [运行时统计](#26-运行时统计)
27. [调试与验证层](#27-调试与验证层)
28. [平台支持与原生库](#28-平台支持与原生库)
29. [测试用例](#29-测试用例)
30. [着色器资源文件](#30-着色器资源文件)
31. [设计决策与权衡](#31-设计决策与权衡)
32. [架构重构记录（v3.10.0-SNAPSHOT）](#32-架构重构记录v3100-snapshot)
33. [设备能力与数据映射](#33-设备能力与数据映射)
34. [入口与运行时选项](#34-入口与运行时选项)
35. [兼容矩阵](#35-兼容矩阵)
36. [文档与代码一致性](#36-文档与代码一致性)
37. [Layer 3：per-object 实例数组合并（autoInstance，默认关）](#37-layer-3per-object-实例数组合并autoinstance默认关)

**附录**:
- [附录 A: 纹理格式映射表](#附录-a-纹理格式映射表)
- [附录 B: 顶点属性 Location 映射表](#附录-b-顶点属性-location-映射表)
- [附录 C: 着色器变体系统](#附录-c-着色器变体系统)
- [附录 D: 帧级描述符池增长策略](#附录-d-帧级描述符池增长策略)
- [附录 E: 关键接口说明](#附录-e-关键接口说明)
- [附录 F: 错误处理策略](#附录-f-错误处理策略)
- [附录 G: VulkanFrameInfo 结构](#附录-g-vulkanframeinfo-结构)
- [附录 H: 线程模型](#附录-h-线程模型)
- [附录 I: 性能优化要点](#附录-i-性能优化要点)
- [附录 J: 视口与裁剪矩形状态管理 (ViewportScissorState)](#附录-j-视口与裁剪矩形状态管理-viewportscissorstate)
- [附录 K: 稀疏描述符集绑定器 (SparseSetBinder)](#附录-k-稀疏描述符集绑定器-sparsesetbinder)
- [附录 L: 管线布局工厂 (PipelineLayoutFactory)](#附录-l-管线布局工厂-pipelinelayoutfactory)
- [附录 M: 绑定计划构建器 (BindingPlanBuilder)](#附录-m-绑定计划构建器-bindingplanbuilder)
- [附录 N: 计划驱动集解析器 (PlanDrivenSetResolver)](#附录-n-计划驱动集解析器-plandrivensetresolver)

---

## 1. 概述

`jme3-lwjgl3-vulkan` 是 jMonkeyEngine (jME3) 引擎的 **Vulkan 渲染后端模块**。它完全替代了传统的 OpenGL 渲染路径，基于 Vulkan 1.2 API 实现了 jME3 的 `Renderer` 接口，为引擎提供了现代化的低开销图形 API 支持。

### 1.1 核心特性

| 特性 | 说明 |
|------|------|
| **Vulkan 1.2** | 基于 Vulkan 1.2 核心 API，使用 Dynamic Rendering (KHR) 扩展 |
| **SDL3 窗口系统** | 使用 SDL3（`lwjgl-sdl`）管理窗口生命周期和事件 |
| **SPIR-V 反射** | 通过 SPIRV-Cross (spvc) 自动反射着色器资源绑定（含采样器数组长度） |
| **Shaderc 编译** | 运行时将 GLSL 源码编译为 SPIR-V 字节码 |
| **VMA 内存管理** | 使用 Vulkan Memory Allocator 统一管理 GPU 显存 |
| **帧槽轮转** | MAX_FRAMES_IN_FLIGHT = 2 的 Fence/Semaphore 帧同步机制 |
| **描述符分层缓存** | 基于频率层的描述符集绑定优化 |
| **延迟资源释放** | 防止 GPU 仍在使用时提前销毁资源 |
| **Dynamic Rendering** | 无需创建 VkRenderPass，使用 KHR_dynamic_rendering |
| **完整五阶段图形管线** | VS / TCS / TES / GS / FS，几何与曲面细分按设备特性条件声明 |
| **计算着色器** | 支持 Compute Shader 的调度与执行 |
| **主窗口 MSAA** | `AppSettings.setSamples(N)` 时 default pass 渲染到多重采样附件并 resolve |
| **分层磁盘缓存** | 适配后 GLSL、最终 SPIR-V、`VkPipelineCache` 三层持久化，冷启动可复用 |
| **per-task GPU 计时** | `VkQueryPool` timestamp，`Caps.GpuTimerQuery` + `Renderer.getProfilingTime()` |
| **动态网格环形槽** | `updateData` / 整体替换 buffer 都不再逐帧重建 VMA 资源 |

### 1.2 与 OpenGL 后端的核心差异

| 维度 | OpenGL 后端 | Vulkan 后端 |
|------|------------|------------|
| 状态模型 | 全局隐藏状态机 | 显式快照 + 无状态命令构建 |
| 着色器 | GLSL 直接编译 | GLSL -> SPIR-V -> VkShaderModule |
| 资源绑定 | glUniform / glBindTexture | DescriptorSet + SPIR-V 反射 |
| 帧同步 | glFinish / SwapBuffers | Semaphore + Fence 轮转 |
| 内存管理 | 驱动隐式管理 | VMA 显式分配 |
| 渲染通道 | Framebuffer + RenderPass | Dynamic Rendering (无 RenderPass) |
| 窗口系统 | GLFW（`jme3-lwjgl3`） | SDL3（`lwjgl-sdl`） |
| 着色器阶段 | 由 `jme3-lwjgl3` 的 GL 编译器链决定 | VS/TCS/TES/GS/FS，`Caps` 按设备特性声明 |

---

## 2. 模块依赖与构建

### 2.1 Gradle 依赖关系

`build.gradle` 是唯一权威来源（`jmeVersion = 3.10.0-beta3`、`lwjglVersion = 3.4.3`）：

```
jme3-lwjgl3-vulkan
├── api: jme3-core          (jME3 引擎核心)
├── api: jme3-desktop       (桌面平台支持)
├── api: jme3-lwjgl3        (LWJGL3 基础绑定 + SDL 输入实现)
├── api: lwjgl (base)       (LWJGL 核心)
├── api: lwjgl-sdl          (SDL3 窗口/事件/输入)
├── api: lwjgl-vulkan       (Vulkan 绑定)
├── api: lwjgl-shaderc      (Shaderc 着色器编译)
├── api: lwjgl-spvc         (SPIRV-Cross 反射)
└── api: lwjgl-vma          (Vulkan Memory Allocator)
```

> 注意：本模块**不再**依赖 `lwjgl3-awt`、`lwjgl-glfw`、`lwjgl-jemalloc`、
> `lwjgl-opengl`、`lwjgl-openal`。SDL3 输入类
> （`com.jme3.input.lwjgl.SdlMouseInput` / `SdlKeyInput` / `SdlJoystickInput`）
> 来自 **jme3-lwjgl3** 依赖，不在本仓库源码里。

### 2.2 原生库支持平台

`runtimeOnly` 声明了 shaderc / spvc / vma 的以下平台变体
（`lwjgl-vulkan` 只额外声明 macOS，Windows/Linux 使用系统 loader）：

| 平台 | 架构 |
|------|------|
| Windows | x64、arm64 |
| Linux | x64、arm64 |
| macOS | x64 (Intel)、arm64 (Apple Silicon，MoltenVK) |

> 未声明 Windows x86 与 Linux arm32；`lwjgl` / `lwjgl-sdl` 由 `lwjgl-bom` 管理，
> 未额外指定 native classifier。

### 2.3 构建产物与任务

```groovy
group   = 'io.github.icyboxs'
version = findProperty('snapshotVersion') ?: '0.0.5'
publishedName = 'jme3-lwjgl3-vulkan'
// Jar: Automatic-Module-Name = io.github.icyboxs.jme3.vulkan
//      排除 **/*.java、**/*.kt、IDE 元数据与日志；保留 com/jme3/asset/Vulkan.cfg
// 发布：sourcesJar / javadocJar 均为仅含 LICENSE 的占位包（二进制发行）
```

| 任务 | 作用 |
|------|------|
| `.\gradlew build` | 编译 + 单测（`options.release = 11`、`-Werror`） |
| `.\gradlew runVulkan "-Pexample=<主类>"` | 用 Vulkan 后端跑一个 demo（macOS 自动加 `-XstartOnFirstThread`） |
| `.\gradlew gpuSmoke` | 每个 demo 独立 JVM 跑 60 帧，校验层强制开启（§29.3） |
| `.\gradlew docCheck` | 断言 `src/main/java` 下每个类都在本文档中出现（§36） |
| `.\gradlew publishToMavenLocal` | 本地发布；Central 走 `publishAggregationToCentralPortal` |

---

## 3. 整体架构

### 3.1 架构分层图

```
┌─────────────────────────────────────────────────────────────────┐
│                    jME3 引擎核心层 (jme3-core)                    │
│   Application → RenderManager → Renderer 接口调用                 │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│              入口/窗口层 (com.jme3.renderer.vulkan.window)         │
│   VulkanLauncher / VulkanSystemDelegate / VulkanBackend             │
│   → VulkanContext (WindowHost)：SDL3 窗口、主循环、输入设备管理      │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    渲染器层 (VKRenderer)                           │
│   实现 Renderer 接口 → FrontendStateTracker → DrawQueue           │
│   (前端状态快照、绘制命令收集、资源失效通知)                          │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    运行时层 (VulkanRuntime)                    	　│
│   Lifecycle │ Facade │ FrameLoop │ State                        │
│   (设备管理、资源协调、帧驱动、状态容器)                              　│
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    帧驱动层 (VulkanFrameDriver)                  │
│   Semaphore/Fence 轮转 → Acquire → Record → Submit → Present     │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    命令录制层 (DefaultFrameRecorder)              │
│   Barrier → Compute → BeginRendering → Draw → EndRendering      │
│   → Copy → Present Transition                                   │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    执行层 (DrawExecutor)                         │
│   Pipeline 绑定 → DescriptorSet 写入 → Push Constant → Draw      │
└───────────────────────────┬─────────────────────────────────────┘
                            │
┌───────────────────────────▼─────────────────────────────────────┐
│                    Vulkan 底层 (VkContext + LWJGL)                │
│   Instance → PhysicalDevice → Device → Queue → Swapchain         │
│   VMA Allocator → Shaderc → SPIRV-Cross                          │
└─────────────────────────────────────────────────────────────────┘
```

### 3.2 核心设计原则

1. **无状态命令构建**: 每次绘制都基于完整的 `RendererStateSnapshot` 快照构建 `DrawCmd`，不依赖 OpenGL 式的全局状态残留
2. **SPIR-V 驱动反射**: 通过 SPIRV-Cross 自动提取着色器中的资源绑定信息，无需手动维护 DescriptorSetLayout
3. **帧槽轮转同步**: 使用 2 帧在飞 (MAX_FRAMES_IN_FLIGHT) 的 Fence/Semaphore 机制实现 CPU-GPU 并行
4. **延迟资源释放**: 通过 `VulkanDeferredReleaseQueue` 确保 GPU 不再使用资源后才真正销毁
5. **全局缓存去重**: VkShaderModule、VkPipeline、VkPipelineLayout、VkDescriptorSetLayout 均基于 Hash 全局缓存，最大化复用
6. **窗口宿主抽象**: 后端其余代码只依赖 `WindowHost`（窗口句柄/尺寸/可渲染状态/标题/Runtime/Renderer），`VulkanContext` 继承 `LwjglWindow` 仅作为实现细节（§34.1）
7. **启动期与运行期分离**: 着色器适配 / SPIR-V / 驱动管线缓存落盘解决冷启动；运行期只做逐 draw 的打包与绑定（§30.3.1、§34.4）

---

## 4. VulkanRuntime 组件拆分

`VulkanRuntime` 采用 **单一状态容器 + 多组件协作** 的架构，将职责拆分为 5 个独立组件：

```
VulkanRuntime
  │
  ├─ VulkanRuntimeState (s)     ← 统一状态容器，持有所有子系统的引用
  │   ├─ settings, window(SdlWindow), vk, rf
  │   ├─ meshManager, textureManager, frameBufferManager
  │   ├─ pipelineManager, shaderManager, samplerManager
  │   ├─ materialManager, materialDesc, bufferObjectManager
  │   ├─ descriptors, frameDesc[], commands, frameDriver
  │   ├─ renderTargetManager, deferredReleaseQueue
  │   ├─ stats (VulkanRuntimeStats)
  │   ├─ whiteTex / whiteCubeTex / white3DTex / whiteArrayTex
  │   ├─ vsync, mainFbSrgb, linearizeSrgbImages, defaultAnisotropicFilter
  │   ├─ mainSampleCount + mainMsaaColor[]/mainMsaaDepth[]  ← 主窗口 MSAA（§35.5）
  │   ├─ taskProfiler (GpuTaskProfiler)                     ← per-task GPU 计时
  │   ├─ currentFrameSlot: int                ← 当前帧槽位索引
  │   ├─ reshapeRequested: AtomicBoolean      ← 窗口尺寸变化标记
  │   ├─ angle: float, lastTimeNs: long       ← 动画角度/时间戳
  │   └─ cleaningUp: AtomicBoolean            ← 清理防重入标记
  │
  ├─ VulkanRuntimeLifecycle       ← 生命周期管理 (init / cleanup / recreateSwapchain)
  ├─ VulkanRuntimeFacade          ← 外观模式代理层 (对外暴露资源访问 API)
  ├─ VulkanRuntimeFrameLoop       ← 帧循环驱动 (renderFrame)
  └─ VulkanRuntimeStats           ← 运行时统计计数器
```

### 4.1 VulkanRuntimeLifecycle

负责所有子系统的有序初始化和逆序销毁：

```
init(windowHandle)
  ├─ 1. initWindow()                    → SdlWindow 包装
  ├─ 2. initContextAndPassKey()         → VkContext + PassKey + SamplerManager
  │                                        + refreshDefaultPassKey()（含主窗口 MSAA 采样数）
  ├─ 3. initResources()                 → VkResourceFactory + MeshManager + TextureManager
  │                                        + FrameBufferManager + BufferObjectManager
  │                                        + createWhiteFallbacks()（2D/Cube/3D/Array 占位纹理）
  ├─ 4. initDescriptorsAndMaterials()   → VulkanDescriptors + MaterialDescriptors
  │                                        + MaterialManager + FrameDescriptors[]
  ├─ 5. initPipelineAndCommands()       → VulkanShaders + PipelineManager + VulkanCommands
  └─ 6. initRenderTargetsAndFrameDriver() → RenderTargetManager + FrameDriver
                                            （VkContext.init 内已建立 VkPipelineCache 与 timestamp query pool）

cleanup()
  ├─ cleanupManagersAndCaches()         → 销毁所有资源管理器 + 延迟释放队列
  ├─ cleanupFrameAndTargets()           → 销毁 FrameDriver + Commands + RenderTargetManager
  ├─ cleanupShadersDescriptorsAndFactory() → 销毁 Shaders + Descriptors + ResourceFactory + SamplerManager
  └─ cleanupContextAndWindow()          → 销毁 VkContext（含落盘 VkPipelineCache）+ Window 引用置空
```

`recreateSwapchain()` 先做 `fbW/fbH > 0` 与 surface extent 边界检查（§8.3），再
`renderTargetManager.recreate()`、刷新 `defaultPassKey` 并同步 `PipelineManager`
的默认 PassKey，最后 `commands.ensureForSwapchain(imageCount)`。

### 4.2 VulkanRuntimeFacade

外观模式代理层，为 `VKRenderer` 提供统一的资源访问入口：

| 方法类别 | 示例方法 | 说明 |
|----------|----------|------|
| 网格管理 | `getOrCreateMeshGpu()` / `destroyMeshGpu()` / `refreshMeshBuffers()` / `invalidateAllMeshGpu()` | GPU 网格资源的创建、刷新与销毁 |
| 实例缓冲 | `getOrCreateInstanceBuffer()` / `getDefaultVertexBuffer()` | 实例化顶点缓冲 |
| 纹理管理 | `getOrCreateVkTexture()` / `invalidateVkTexture()` / `invalidateVkTextureByImage()` / `modifyTexture()` | GPU 纹理资源的创建与失效 |
| 占位纹理 | `getWhiteTexture(imageViewType)` | 与 sampler 维度匹配的 2D/Cube/3D/Array 白色占位 |
| 采样器 | `getOrCreateSampler()` / `chooseSamplerForTex0()` / `chooseSamplerForLight()` | 采样器创建与选择 |
| 描述符 | `allocDescriptorSetByLayout()` / `writeSingleImageToSet()` / `writeSampledImageArray()` / `writeSingleBufferToSet()` | 描述符集分配与写入 |
| 管线 | `getOrCreatePipeline()` / `getPipelineUboLayout()` / `getPipelineBindingPlan()` / `getPipelinePushConstantLayout()` | 管线创建与布局查询 |
| 计算管线 | `getOrCreateComputePipeline()` / `getComputeBindingPlan()` / `getPipelineUboLayoutForCompute()` | 计算管线与绑定计划 |
| 帧缓冲 | `readFrameBuffer()` / `deleteFrameBuffer()` / `getPassKey()` | 帧缓冲读取、删除与 PassKey 校验（§21.6） |
| 内部附件 | `createInternalTexture()` / `createInternalDepthTexture()` / `createInternalMultisampleColor/Depth()` | MSAA / 无 `Texture` 的 RenderBuffer |
| 主窗口 MSAA | `mainSampleCount()` / `getOrCreateMainMsaaColor/Depth()` / `destroyMainMsaaResources()` | 按 frame slot 缓存的多重采样附件 |
| SSBO | `getOrCreateBufferObject()` / `updateBufferObjectData()` / `deleteBufferObject()` | 存储缓冲对象管理 |
| 存储描述符 | `writeStorageBufferToSet()` / `writeStorageImageToSet()` | Storage Buffer/Image 描述符写入 |
| sRGB | `setMainFrameBufferSrgb()` / `setLinearizeSrgbImages()` | sRGB 工作流控制 |

### 4.3 VulkanRuntimeFrameLoop

帧循环驱动，负责每帧的渲染调度：

```
renderFrame(tpf, recorder, clearColor)
  ├─ 检查清理标记 → 跳过
  ├─ 检查 reshapeRequested → 触发 recreateSwapchain()
  ├─ 更新角度/时间
  ├─ 检查帧缓冲尺寸 → 零尺寸时丢弃绘制
  ├─ 构建 VulkanFrameInfo
  └─ frameDriver.renderOneFrame(commands, recorder, frameInfo)
      └─ 返回 NEEDS_SWAPCHAIN_RECREATE → 设置 reshapeRequested
```

---

## 5. 包结构与类职责

### 5.1 包总览

```
com.jme3.renderer.vulkan/                # 入口、总控与能力声明
├── VKRenderer                          # Renderer + VkCommandRecorder 实现（构造注入 + rebind）
├── VulkanRuntime                       # 运行时总控（state + lifecycle + facade + frameLoop）
├── VulkanRuntimeOptions                # 属性/环境变量解析（§34.2）
├── VulkanBackend                       # 编程式嵌入入口（createContext/Runtime/Renderer）
├── VulkanLauncher                      # 命令行启动器（不改应用代码切换后端）
├── VulkanSystemDelegate                # JmeDesktopSystem 委托（注册 VulkanContext）
├── VulkanCaps                          # jME Caps/Limits 映射（§33）
├── VulkanDeviceLimits                  # 不可变设备能力快照
├── VkCommandRecorder                   # 命令录制接口
├── VkDebugFlags                        # 编译期/属性调试开关（§27.3）
│
├── runtime/                            # 运行时组件拆分
│   ├── VulkanRuntimeState              # 统一状态容器（管理器私有字段 + getter）
│   ├── VulkanRuntimeLifecycle          # 生命周期（init/cleanup/recreateSwapchain）
│   ├── VulkanRuntimeFacade             # 外观代理（依赖管理器接口）
│   ├── VulkanRuntimeFrameLoop          # 帧循环驱动
│   ├── VulkanRuntimeStats              # 统计计数器（§26）
│   └── GpuTaskProfiler                 # per-task GPU timestamp 查询池（§31.5）
│
├── context/                            # Vulkan 核心对象
│   ├── VkContext                       # Instance/Device/Queue/Surface/VMA/PipelineCache
│   └── VkDeviceSelector                # 物理设备评分、扩展检查、队列族、深度格式
│
├── window/                             # 窗口与宿主契约
│   ├── VulkanContext                   # JmeContext 实现 + SDL3 窗口/主循环/输入
│   ├── SdlWindow                       # SDL 窗口包装（句柄/尺寸/Surface 依据）
│   ├── WindowHost                      # 后端与窗口的最小契约（§34.1）
│   └── LwjglVulkanContext              # @Deprecated 别名（extends VulkanContext）
│
├── render/                             # 帧渲染与命令执行
│   ├── VulkanFrameDriver               # Acquire/Submit/Present + Fence/Semaphore（§9）
│   ├── VulkanFrameInfo                 # 单帧只读数据包
│   ├── VulkanCommands                  # CommandPool / per-image CommandBuffer
│   ├── VulkanDescriptors               # Per-Draw UBO 管理（§14）
│   ├── DefaultFrameRecorder            # 按 RenderPass 录制（§10.5）
│   ├── DrawExecutor                    # 单条 DrawCmd 执行（含合并分支）
│   ├── DrawQueue                       # 绘制收集、按目标分 Pass、排序（§18）
│   ├── SparseSetBinder                 # 稀疏描述符集窗口绑定
│   └── ViewportScissorState            # 视口/裁剪状态缓存与 Y 翻转
│
├── swapchain/                          # 交换链
│   └── VulkanSwapchain                 # 创建/重建/销毁、布局追踪、present mode
│
├── shader/                             # 着色器编译、适配与缓存
│   ├── VulkanShaders                   # VkShaderModule 缓存 + SPIR-V 磁盘命中
│   ├── ShaderArtifact                  # module/spirv/sourceHash/stage
│   ├── ShaderStageSet                  # 图形管线实际 stage 集合（VS/TCS/TES/GS/FS）
│   ├── ShaderSourceExtractor           # 源码提取/缓存/defines 注入（含点精灵守卫）
│   ├── VulkanShaderAdapter             # jME GLSL → Vulkan GLSL 适配调度
│   ├── GlslToSpirv                     # Shaderc 两次语义编译（OpenGL 4.5 / Vulkan 1.2）
│   ├── SpirvCrossGlsl                  # SPIR-V → 规范化 GLSL 450
│   ├── VulkanShaderNormalizer          # union UBO / sampler set / location / push constant
│   ├── UboDataPacker                   # jME Uniform → float[] 通用打包
│   ├── ShaderAdapterDiskCache          # 适配结果磁盘缓存（adapter-v5-*）
│   └── SpirvDiskCache                  # 最终 SPIR-V 磁盘缓存（spv-v5-*）
│
├── pipeline/                           # 管线键与 VkPipeline 封装
│   ├── VulkanPipeline                  # VkPipeline + VkPipelineLayout
│   ├── VkPipelineKey                   # 图形管线状态键（§12.1）
│   ├── VkComputePipelineKey            # 计算管线键
│   ├── VkShaderKey                     # 五阶段 hash 组合 + variant
│   ├── VkVariantKey                    # hasColorMap/hasColor/hasLightMap
│   ├── PassKey                         # 颜色附件数组/深度格式/采样数
│   └── VkVertexInputInfo               # 顶点输入属性（location/component/format）
│
├── reflection/                         # SPIR-V 反射与绑定计划模型
│   ├── SpirvReflector                  # 多阶段反射合并（SPIRV-Cross）
│   ├── SpirvStageParser                # 单阶段解析（含数组维度、push constant 成员）
│   ├── BindingMerger                   # (set,binding,type) 合并
│   ├── VkReflectionManager             # 反射结果缓存
│   ├── VkReflectionResult              # bindings/uboMembers/pushConstants/stageInputs
│   ├── VkReflectionCacheKey            # 反射缓存键
│   ├── PipelineDescriptorBindingPlan   # 管线级绑定计划
│   ├── ParamBindingPlan                # 参数槽位计划（BindingSlot）
│   ├── SetBindingPlan                  # Set 级计划（entries/cacheClass/dynamic）
│   ├── BindingPlanEntry                # 单条绑定（含 kind/descriptorCount）
│   ├── DynamicBindingRef               # 动态偏移顺序引用
│   ├── CacheClass                      # MATERIAL/PER_FRAME/PER_DRAW/NONE
│   ├── VkPipelineLayoutSignature       # 管线布局签名（含 descriptorCount）
│   └── VkPushConstantRangeInfo         # push constant 范围
│
├── resource/                           # GPU 资源工厂与封装
│   ├── VkResourceFactory               # Buffer/Image/Texture 创建 + 传输批处理
│   ├── VkBufferFactory                 # VMA Buffer 策略
│   ├── VkTextureFactory                # VMA Image + staging 上传 + 附件视图
│   ├── VkTransferBatch                 # 多次上传合并为单次提交
│   ├── PixelReader                     # GPU → CPU 回读（含格式转换/翻转）
│   ├── VkBuffer                        # VkBuffer + allocation + mappedPointer
│   ├── VkTexture                       # VkImage + view + sampler + sourceImage
│   ├── VkDepthResources                # 深度资源
│   ├── VkFrameBufferGpu                # FrameBuffer 的 GPU 附件集合
│   ├── VkOffscreenTarget               # 离屏颜色/深度目标
│   ├── VkUboLayout                     # UBO 字段/偏移/切片
│   ├── VkPushConstantLayout            # per-object push constant 布局
│   ├── VkFormats                       # Image.Format ↔ VkFormat 唯一映射（§33.3）
│   └── manager/                        # 资源管理器（接口 + 实现）
│       ├── MeshManager                 + VulkanMeshManager
│       ├── TextureManager              + VulkanTextureManager
│       ├── SamplerManager              + VulkanSamplerManager
│       ├── FrameBufferManager          + VulkanFrameBufferManager
│       ├── RenderTargetManager         + VulkanRenderTargetManager
│       ├── MaterialManager             + VulkanMaterialManager
│       ├── BufferObjectManager         + VulkanBufferObjectManager
│       ├── PipelineManager             + VulkanPipelineManager
│       ├── VertexDataConverter         # 去交错/归一化/Half/Double → float32
│       ├── VertexLayoutResolver        # 反射 stageInput → 顶点属性
│       ├── VulkanDeferredReleaseQueue  # 延迟释放（§25）
│       ├── VkSamplerKey                # 采样器去重键
│       └── VkMaterialKey               # 材质描述符键
│
├── descriptor/                         # 描述符池与布局
│   ├── VulkanFrameDescriptors          # 帧级池（自动增长/保留 16 池）
│   ├── VulkanMaterialDescriptors       # 材质级池
│   ├── PipelineLayoutFactory           # SetLayout/PipelineLayout 缓存
│   └── BindingPlanBuilder              # 反射 → 绑定计划
│
├── binding/                            # 描述符绑定（扁平化）
│   ├── DescriptorSetBinder             # 接口
│   ├── DefaultDescriptorSetBinder      # 实现（含每 draw 快路径）
│   ├── DescriptorBindRequest           # 池化请求
│   ├── DescriptorBindResult            # 稀疏 set 索引 + 动态偏移
│   ├── HighFrequencySetProvider        # 高频集提供者接口
│   ├── HighSetResolveResult            # 高频集解析结果
│   ├── FrameSetCache                   # 帧级描述符缓存
│   ├── ObjectHighBindingProvider       # 对象级高频提供者
│   ├── PlanDrivenSetResolver           # 计划驱动写入（按帧隔离缓存）
│   ├── MaterialSetKey                  # 材质集缓存键
│   └── FrameSetKey                     # 帧级集缓存键
│
├── cmd/                                # 命令模型
│   ├── DrawCmd / ComputeCmd / CopyCmd  # 对象池复用
│   ├── DrawCmdBuilder                  # 状态+材质+网格 → DrawCmd
│   ├── RendererStateSnapshot           # 不可变状态快照
│   ├── MaterialResolvePlan             # 材质解析结果/工具
│   ├── MaterialSnapshotKey             # 材质快照键
│   ├── MaterialBatchKey                # 批次排序键
│   ├── TextureFingerprint              # 单元 3..15 的 64 位纹理指纹
│   └── AutoInstanceMergeRule           # Layer 3 合并谓词（§37）
│
├── mesh/                               # 网格 GPU 资源
│   ├── VkMeshGpu                       # VBO/IBO 环形槽集合
│   └── MeshBufferState                 # 纯 CPU buffer 身份/长度比较
│
├── state/                              # 前端状态
│   └── FrontendStateTracker            # jME Renderer 状态追踪
│
└── util/                               # 工具
    ├── VKUtil                          # Vulkan 通用工具（_CHECK_ 等）
    ├── ShadercUtil                     # raw GLSL → SPIR-V（Shaderc）
    ├── VkBarrierUtil                   # 图像屏障/布局转换
    ├── FrameLimiter                    # CPU 帧率限制（原系统层 Sync）
    ├── VulkanCacheDirectory            # 缓存根目录解析（§34.4）
    └── VulkanPipelineCacheStore        # VkPipelineCache 落盘/清理

com.jme3.util.vulkan/                   # 内部工具（IOUtils，不参与公开 API）
```

### 5.2 核心类职责一览

| 类名 | 包路径 | 职责 |
|------|--------|------|
| `VKRenderer` | `renderer.vulkan` | 实现 jME3 `Renderer` 与 `VkCommandRecorder`；`rebind(runtime)` 支持上下文重启时保持 Renderer 身份 |
| `VulkanRuntime` | `renderer.vulkan` | 运行时总控，协调生命周期、帧循环、资源管理 |
| `VulkanLauncher` | `renderer.vulkan` | 命令行入口：设置 `jme3.renderer=vulkan` + 系统委托后反射调用应用 `main` |
| `VulkanBackend` | `renderer.vulkan` | 嵌入入口：`createContext` / `createRuntime(settings, sdlWindow)` / `createRenderer` |
| `VulkanSystemDelegate` | `renderer.vulkan` | jME3 系统委托（`extends JmeDesktopSystem`），仅支持 `Display` 上下文；提供 `Vulkan.cfg` |
| `VulkanRuntimeOptions` | `renderer.vulkan` | 所有属性/环境变量开关的统一读取入口 |
| `VulkanCaps` | `renderer.vulkan` | `VulkanDeviceLimits` → jME `Caps`/`Limits` 映射（无 GPU 单测可跑） |
| `VulkanDeviceLimits` | `renderer.vulkan` | 物理设备 limits/features 的不可变快照 |
| `VkDebugFlags` | `renderer.vulkan` | 调试开关（`SHADER_PRINT_*`、`UBO_DEBUG_*`、`PIPELINE_CACHE_VERIFY` 等） |
| **VulkanRuntime 组件拆分** | | |
| `VulkanRuntimeState` | `renderer.vulkan.runtime` | 统一状态容器（管理器私有字段 + 接口类型 + getter/setter；MSAA 附件、taskProfiler、占位纹理） |
| `VulkanRuntimeLifecycle` | `renderer.vulkan.runtime` | 生命周期管理（init/cleanup/recreateSwapchain/resolveMainSamples） |
| `VulkanRuntimeFacade` | `renderer.vulkan.runtime` | 外观模式代理层，对外暴露资源访问 API |
| `VulkanRuntimeFrameLoop` | `renderer.vulkan.runtime` | 帧循环驱动（renderFrame 调度） |
| `VulkanRuntimeStats` | `renderer.vulkan.runtime` | 运行时统计计数器（管线/着色器/描述符/帧阶段/丢弃/合并） |
| `GpuTaskProfiler` | `renderer.vulkan.runtime` | per-task GPU 时间戳查询池（slot × capacity × 2） |
| **上下文/窗口层** | | |
| `VkContext` | `renderer.vulkan.context` | Vulkan 核心对象封装（Instance/Device/Queue/Surface/VMA） |
| `VkDeviceSelector` | `renderer.vulkan.context` | 物理/逻辑设备选择器（从 VkContext 拆分出评分选择、扩展检查和深度格式探测；支持 `jme3.vulkan.device` 覆盖评分） |
| `VulkanContext` | `renderer.vulkan.window` | `JmeContext` + `WindowHost` 实现：SDL3 窗口、主循环、SDL 输入、上下文重启（复用 Renderer） |
| `SdlWindow` | `renderer.vulkan.window` | SDL 窗口包装器（句柄/像素尺寸/Surface 绑定依据） |
| `WindowHost` | `renderer.vulkan.window` | 后端与窗口宿主的最小契约（句柄/尺寸/可渲染/标题/Runtime/Renderer） |
| `LwjglVulkanContext` | `renderer.vulkan.window` | `@Deprecated`，仅作为 `VulkanContext` 的兼容别名 |
| **帧渲染层** | | |
| `VulkanFrameDriver` | `renderer.vulkan.render` | 帧同步控制（Semaphore/Fence/Acquire/Submit/Present） |
| `VulkanFrameInfo` | `renderer.vulkan.render` | 帧信息封装（VkContext/Runtime/Swapchain/尺寸/clearColor） |
| `VulkanCommands` | `renderer.vulkan.render` | 命令池和命令缓冲区生命周期管理 |
| `VulkanDescriptors` | `renderer.vulkan.render` | Per-Draw UBO 管理（持久映射/切片分配/写入） |
| `DefaultFrameRecorder` | `renderer.vulkan.render` | 命令缓冲区录制（Barrier/Rendering/Draw/Copy） |
| `DrawExecutor` | `renderer.vulkan.render` | 单条 DrawCmd 的实际 Vulkan 命令执行 |
| `SparseSetBinder` | `renderer.vulkan.render` | 稀疏描述符集绑定器（按连续 Set 窗口拆分） |
| `ViewportScissorState` | `renderer.vulkan.render` | 视口/裁剪矩形状态缓存与坐标转换 |
| `DrawQueue` | `renderer.vulkan.render` | 绘制命令收集/排序/分发（从 queue/ 移入 render/） |
| **交换链** | | |
| `VulkanSwapchain` | `renderer.vulkan.swapchain` | 交换链创建/重建/销毁 |
| **着色器层** | | |
| `VulkanShaders` | `renderer.vulkan.shader` | VkShaderModule 管理、GLSL→SPIR-V 编译缓存、SPIR-V 磁盘命中 |
| `ShaderArtifact` | `renderer.vulkan.shader` | 着色器产物封装（module/spirv/sourceHash/stage） |
| `VulkanShaderAdapter` | `renderer.vulkan.shader` | 标准 jME3 GLSL → Vulkan GLSL 适配调度（最多 5 阶段，§30.3） |
| `GlslToSpirv` | `renderer.vulkan.shader` | Shaderc 两次语义编译（OpenGL 4.5 / Vulkan 1.2） |
| `SpirvCrossGlsl` | `renderer.vulkan.shader` | SPIR-V → 无宏、无 include 的规范化 GLSL 450 |
| `VulkanShaderNormalizer` | `renderer.vulkan.shader` | union UBO、sampler set、location 重排、push constant 分区、autoInstance SSBO 变体 |
| `ShaderSourceExtractor` | `renderer.vulkan.shader` | 源码提取/缓存、defines 注入、POINT_SPRITE 守卫 |
| `UboDataPacker` | `renderer.vulkan.shader` | jME `Uniform` → `float[]` 通用打包（旧路径/A-B 对照） |
| `ShaderAdapterDiskCache` | `renderer.vulkan.shader` | 适配结果磁盘缓存（`adapter-v5-<sha256>.bin`） |
| `SpirvDiskCache` | `renderer.vulkan.shader` | 最终 SPIR-V 磁盘缓存（`spv-v5-<stage>-<sha256>.spv`） |
| `ShaderStageSet` | `renderer.vulkan.shader` | 图形管线实际使用的 shader stage 集合（VS/TCS/TES/GS/FS，含源码与哈希） |
| **管线层** | | |
| `VulkanPipeline` | `renderer.vulkan.pipeline` | VkPipeline + VkPipelineLayout + 描述符集布局封装 |
| `VulkanPipelineManager` | `renderer.vulkan.resource.manager` | 管线全局缓存管理（含计算管线+顶点布局+绑定计划） |
| `PipelineLayoutFactory` | `renderer.vulkan.descriptor` | 管线布局工厂（VkPipelineLayout + VkDescriptorSetLayout 创建与缓存） |
| `VkPipelineKey` | `renderer.vulkan.pipeline` | 图形管线状态唯一标识 |
| `VkComputePipelineKey` | `renderer.vulkan.pipeline` | 计算管线状态唯一标识（仅含 compHash） |
| `VkShaderKey` | `renderer.vulkan.pipeline` | 着色器组合键（vert/tesc/tese/geom/frag hash + variant） |
| `VkVariantKey` | `renderer.vulkan.pipeline` | 着色器变体开关（hasColorMap/hasColor/hasLightMap） |
| `PassKey` | `renderer.vulkan.pipeline` | 渲染通道格式配置（颜色/深度格式/采样数） |
| `VkVertexInputInfo` | `renderer.vulkan.pipeline` | 顶点输入信息封装 |
| **反射层** | | |
| `SpirvReflector` | `renderer.vulkan.reflection` | SPIR-V 二进制反射（SPIRV-Cross，合并 5 个图形阶段结果） |
| `SpirvStageParser` | `renderer.vulkan.reflection` | 单阶段 SPIR-V 解析（spvc API） |
| `BindingMerger` | `renderer.vulkan.reflection` | 多阶段同 (set,binding,type) 合并策略 |
| `VkReflectionManager` | `renderer.vulkan.reflection` | 反射结果缓存管理 |
| `VkReflectionResult` | `renderer.vulkan.reflection` | 反射结果数据（bindings/uboMembers/pushConstants/stageInputs） |
| `PipelineDescriptorBindingPlan` | `renderer.vulkan.reflection` | 管线级描述符绑定计划 |
| `ParamBindingPlan` | `renderer.vulkan.reflection` | 参数绑定计划（UBO 成员名→偏移量映射） |
| `SetBindingPlan` | `renderer.vulkan.reflection` | Set 级绑定计划 |
| `BindingPlanEntry` | `renderer.vulkan.reflection` | 描述符绑定条目（binding/type/dynamic/stageFlags/name） |
| **资源层（工厂）** | | |
| `VkResourceFactory` | `renderer.vulkan.resource` | Vulkan 资源工厂（Buffer/Image/ImageView/Texture 创建） |
| `VkBufferFactory` | `renderer.vulkan.resource` | VMA Buffer 专用创建器（Host/Device 内存策略） |
| `VkTextureFactory` | `renderer.vulkan.resource` | VMA Image/Texture 专用创建器（Staging 上传流程） |
| `VkTransferBatch` | `renderer.vulkan.resource` | GPU 传输批处理器（合并多次上传为单次提交） |
| `PixelReader` | `renderer.vulkan.resource` | GPU → CPU 像素回读（格式转换/垂直翻转/face+layer） |
| `VkFormats` | `renderer.vulkan.resource` | `Image.Format` ↔ `VkFormat` 唯一映射（颜色/深度/压缩，§33.3） |
| `VkPushConstantLayout` | `renderer.vulkan.resource` | per-object push constant 字段偏移与总大小 |
| `VertexDataConverter` | `renderer.vulkan.resource.manager` | 顶点去交错/归一化/Half/Double → 紧密 float32 |
| `VkBuffer` | `renderer.vulkan.resource` | VkBuffer + VMA Allocation 封装 |
| `VkTexture` | `renderer.vulkan.resource` | VkImage + VkImageView + VkSampler 封装 |
| `VkDepthResources` | `renderer.vulkan.resource` | 深度缓冲资源 |
| `VkFrameBufferGpu` | `renderer.vulkan.resource` | GPU 帧缓冲资源 |
| `VkUboLayout` | `renderer.vulkan.resource` | UBO 内存布局蓝图（字段偏移/切片大小） |
| `VkOffscreenTarget` | `renderer.vulkan.resource` | 离屏渲染目标封装 |
| **资源层（管理器——面向接口设计）** | | |
| `MeshManager` (接口) | `renderer.vulkan.resource.manager` | Mesh 资源管理器接口 |
| `VulkanMeshManager` | `renderer.vulkan.resource.manager` | 网格 GPU 资源管理；每次绘制前 `refresh()` 同步原地更新/整体替换的 buffer |
| `MeshBufferState` | `renderer.vulkan.mesh` | 纯 CPU 的 buffer 身份/长度比较（地形 LOD 替换索引 buffer 的检测） |
| `TextureManager` (接口) | `renderer.vulkan.resource.manager` | 纹理管理器接口 |
| `VulkanTextureManager` | `renderer.vulkan.resource.manager` | 纹理 GPU 资源管理（含 sRGB 线性化控制） |
| `SamplerManager` (接口) | `renderer.vulkan.resource.manager` | 采样器管理器接口 |
| `VulkanSamplerManager` | `renderer.vulkan.resource.manager` | 采样器管理（基于 VkSamplerKey 去重） |
| `FrameBufferManager` (接口) | `renderer.vulkan.resource.manager` | 帧缓冲管理器接口 |
| `VulkanFrameBufferManager` | `renderer.vulkan.resource.manager` | 帧缓冲管理 |
| `RenderTargetManager` (接口) | `renderer.vulkan.resource.manager` | 渲染目标管理器接口 |
| `VulkanRenderTargetManager` | `renderer.vulkan.resource.manager` | 渲染目标管理（含交换链/离屏目标） |
| `MaterialManager` (接口) | `renderer.vulkan.resource.manager` | 材质管理器接口 |
| `VulkanMaterialManager` | `renderer.vulkan.resource.manager` | 材质描述符管理（材质哈希→描述符集映射） |
| `BufferObjectManager` (接口) | `renderer.vulkan.resource.manager` | 缓冲区对象管理器接口 |
| `VulkanBufferObjectManager` | `renderer.vulkan.resource.manager` | SSBO 缓冲区管理 |
| `PipelineManager` (接口) | `renderer.vulkan.resource.manager` | 管线管理器接口 |
| `VulkanPipelineManager` | `renderer.vulkan.resource.manager` | 管线全局缓存管理 |
| `VertexLayoutResolver` | `renderer.vulkan.resource.manager` | 顶点输入布局解析器 |
| `VulkanDeferredReleaseQueue` | `renderer.vulkan.resource.manager` | 延迟释放队列 |
| `VkSamplerKey` | `renderer.vulkan.resource.manager` | 采样器配置键 |
| `VkMaterialKey` | `renderer.vulkan.resource.manager` | 材质配置键 |
| **描述符层** | | |
| `VulkanFrameDescriptors` | `renderer.vulkan.descriptor` | 帧级描述符池（含自动增长策略） |
| `VulkanMaterialDescriptors` | `renderer.vulkan.descriptor` | 材质级描述符集 |
| `PipelineLayoutFactory` | `renderer.vulkan.descriptor` | 管线布局与描述符集布局工厂 |
| `BindingPlanBuilder` | `renderer.vulkan.descriptor` | 描述符绑定计划构建器 |
| **绑定层（扁平化）** | | |
| `DescriptorSetBinder` (接口) | `renderer.vulkan.binding` | 描述符集绑定器接口 |
| `DefaultDescriptorSetBinder` | `renderer.vulkan.binding` | 默认绑定器实现 |
| `PlanDrivenSetResolver` | `renderer.vulkan.binding` | 计划驱动集解析器（按帧隔离缓存） |
| `MaterialSetKey` | `renderer.vulkan.binding` | 材质描述符集缓存键（从 PlanDrivenSetResolver 提取为顶层类） |
| `FrameSetKey` | `renderer.vulkan.binding` | 帧级描述符集缓存键（从 PlanDrivenSetResolver 提取为顶层类） |
| `ObjectHighBindingProvider` | `renderer.vulkan.binding` | 对象级高频绑定提供者 |
| `FrameSetCache` | `renderer.vulkan.binding` | 帧级描述符缓存 |
| **命令模型** | | |
| `DrawCmd` | `renderer.vulkan.cmd` | 绘制命令数据模型（对象池复用） |
| `DrawCmdBuilder` | `renderer.vulkan.cmd` | 绘制命令构建器 |
| `ComputeCmd` | `renderer.vulkan.cmd` | 计算命令数据模型（对象池复用） |
| `CopyCmd` | `renderer.vulkan.cmd` | 拷贝命令数据模型（对象池复用） |
| `RendererStateSnapshot` | `renderer.vulkan.cmd` | 渲染状态快照（不可变） |
| `MaterialBatchKey` | `renderer.vulkan.cmd` | 材质批次排序键 |
| `MaterialResolvePlan` | `renderer.vulkan.cmd` | 材质解析计划 |
| `MaterialSnapshotKey` | `renderer.vulkan.cmd` | 材质快照键 |
| `AutoInstanceMergeRule` | `renderer.vulkan.cmd` | Layer 3 自动实例化合并白名单：不是纯函数谓词集合（需要 `VkMeshGpu` 身份），产出 `[stats] instanceMerge:` 结构占比，也是合并 pass 的骨架。第 5 条是 `VkMeshGpu` **身份**相等（共享 Mesh 实例化） |
| `TextureFingerprint` | `renderer.vulkan.cmd` | 纹理单元 3..15 的 64 位指纹，作为 `MaterialEntry` 缓存键的第 4 维（C7b 串材质回归） |
| **工具层** | | |
| `FrameLimiter` | `renderer.vulkan.util` | CPU 侧帧率限制（自适应 sleep/yield；原 `system/lwjgl/Sync`） |
| `VulkanCacheDirectory` | `renderer.vulkan.util` | 缓存根目录解析（Windows/macOS/Linux + 属性覆盖） |
| `VulkanPipelineCacheStore` | `renderer.vulkan.util` | `VkPipelineCache` blob 的载入/校验/落盘/清理（§34.4） |
| `VkBarrierUtil` | `renderer.vulkan.util` | 图像屏障、布局转换、swapchain 呈现转换 |

---

## 6. 核心渲染管线流程

### 6.1 完整帧渲染时序

```
[CPU 线程]                                          [GPU 队列]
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
    │  ├─ [Compute] 执行计算命令（所有 pass 之前）       │
    │  ├─ 对每个 pass:                                  │
    │  │   ├─ beginPass: 布局转换 → BeginRendering      │
    │  │   ├─ opaque 绘制（排序后）                     │ ──→ GPU 开始执行
    │  │   ├─ transparent 绘制（提交顺序）              │
    │  │   └─ EndRendering → MSAA resolve（如需要）     │
    │  ├─ Copy 命令执行                                 │
    │  └─ Barrier: SwapchainImage → PRESENT_SRC         │
    │                                                   │
    ├─ 9. endCommandBuffer(cmd)                         │
    ├─10. QueueSubmit(cmd, fence, renderFinishedSem)    │ ──→ GPU 执行命令
    ├─11. QueuePresent(imageIndex)                      │ ──→ 显示到屏幕
    └─12. frameIndex = (frameIndex+1) % 2               │
```

### 6.2 jME3 引擎调用链

```
SimpleApplication.start()
  └─ JmeSystem / VulkanSystemDelegate.newContext()
      └─ VulkanContext 创建
          ├─ configureSdlVulkanLoader()（macOS 桥接 MoltenVK，§28.3）
          ├─ SDL_InitSubSystem(VIDEO | EVENTS)
          ├─ SDL_CreateWindow(VULKAN flag) + 位置/全屏/DPI
          ├─ SdlKeyInput / SdlMouseInput / SdlJoystickInput（来自 jme3-lwjgl3）
          ├─ VulkanRuntime runtime = new VulkanRuntime(settings)
          ├─ VKRenderer renderer = new VKRenderer(runtime, DrawCmdBuilder, DefaultDescriptorSetBinder)
          │     或 renderer.rebind(runtime)（上下文重启，保持 Renderer 身份）
          ├─ runtime.init(windowHandle)
          │   └─ VkContext.init() → Instance/Surface/Device/Queue/VMA/PipelineCache
          └─ renderer.initialize()（Caps/Limits、DrawExecutor、FrameRecorder）

主循环 (VulkanContext.runLoop()):
  ├─ pollSdlEvents(true)              ← 先处理退出/resize 事件
  ├─ listener.update()                ← jME3 场景更新
  ├─ runtime.renderFrame()            ← Vulkan 渲染
  │   └─ frameLoop.renderFrame()
  │       └─ frameDriver.renderOneFrame()
  │           └─ recorder.recordFrame()
  │               └─ drawExecutor.executeList()（按 RenderPass）
  ├─ renderer.postFrame()             ← 帧后清理
  ├─ FrameLimiter.sync(targetFramerate) ← 帧率限制
  └─ pollSdlEvents(true)              ← 再轮询一次，降低输入延迟
```

### 6.3 VKRenderer 详细实现

`VKRenderer` 同时实现 jME3 的 `Renderer` 接口和内部的 `VkCommandRecorder` 接口，是引擎与 Vulkan 后端的核心桥梁。**采用构造函数注入模式**，子系统依赖由外部（`VulkanContext` / `VulkanBackend`）创建并注入。

```
VKRenderer
  ├─ 实现 Renderer 接口 (jME3 引擎调用)
  │   ├─ renderMesh()         → 空网格跳过 → meshManager.refresh() → 构建 DrawCmd → 入队
  │   ├─ setShader()          → FrontendStateTracker.setShader()
  │   ├─ setTexture()         → FrontendStateTracker.setTexture()
  │   ├─ setFrameBuffer()     → FrontendStateTracker.setFrameBuffer()
  │   ├─ clearBuffers()       → FrontendStateTracker.setClearBuffers()
  │   ├─ setViewPort()        → FrontendStateTracker.setViewport()
  │   ├─ deleteShader()       → 防御性解绑 + 延迟 GPU 资源清理
  │   ├─ deleteFrameBuffer()  → 防御性解绑 + 延迟 GPU 资源清理
  │   ├─ dispatchCompute()    → 构建 ComputeCmd → 入队
  │   ├─ copyFrameBuffer()    → 构建 CopyCmd → 入队（color/depth 可分别选择）
  │   ├─ readFrameBufferWithFormat() → 先 flushOffscreenDraws()，再回读（§21.5）
  │   └─ startProfiling/stopProfiling/getProfilingTime → DrawQueue taskId + GpuTaskProfiler
  │
  ├─ 实现 VkCommandRecorder 接口 (帧循环调用)
  │   ├─ recordFrame()        → 委托 DefaultFrameRecorder
  │   ├─ hasOffscreenOnlyWork() / recordOffscreenPasses() / onOffscreenWorkFlushed()
  │   └─ （离屏同步回读路径，§21.5）
  │
  ├─ rebind(runtime)          → 上下文重启时换绑新 runtime 并重建 Caps/Limits
  └─ 构造函数注入的组件
      ├─ FrontendStateTracker  ← 内部创建，前端状态追踪
      ├─ DrawQueue             ← 内部创建，绘制命令队列
      ├─ DrawCmdBuilder        ← 外部注入（VulkanContext / VulkanBackend 创建）
      ├─ DefaultDescriptorSetBinder ← 外部注入（FrameSetCache + ObjectHighBindingProvider）
      ├─ DrawExecutor          ← 从 binder 自动组装
      └─ DefaultFrameRecorder  ← 从 stateTracker + drawQueue + drawExecutor 自动组装
```

**关键设计**:
- 所有 `Renderer` 接口方法仅修改 `FrontendStateTracker` 状态或入队命令，**不直接执行 Vulkan 调用**
- `renderMesh()` 先丢弃 `vertexCount == 0` 的空网格（BitmapText 未使用的 atlas page），再调用
  `meshManager.refresh(mesh)` 同步原地更新/整体替换的 buffer，最后构建不可变的 `DrawCmd`
- 许多 OpenGL 特有的方法（如 `glEnable`/`glDisable` 等）保持空实现并附带注释说明
- `discardPendingDraws()` 方法用于帧缓冲尺寸为零时丢弃所有待处理绘制命令
- 上下文重启时**复用同一个 `VKRenderer`**：jME 的 `RenderManager` 与字体上传回调长期持有首次
  抓取的 Renderer，换新对象会让它们继续调用已 cleanup 的旧 runtime（`VulkanContextRestartTest`）

### 6.4 DrawCmdBuilder 构建流程

`DrawCmdBuilder` 负责将 jME3 渲染状态 + Mesh + Material 转换为 `DrawCmd`。**着色器源码工具位于 `shader/` 包**（`ShaderSourceExtractor`、`UboDataPacker`），**材质解析逻辑提取为 `MaterialResolvePlan`**，并把 `BuildShader`（`ShaderStageSet`）随命令一起缓存到命中路径：

```
build(mesh, lod, count, instanceData, snapshot[, meshGpu]) → DrawCmd
  │
  ├─ 1. 提取五阶段着色器源码 (ShaderSourceExtractor)
  │   ├─ 从 Shader 对象获取 vert/tesc/tese/geom/frag 源码
  │   ├─ 缓存到 shaderCache (WeakHashMap<Shader, CachedShaderData>)
  │   └─ 注入 #define 块到 #version 行之后（变体宏 + VULKAN_INSTANCE_SSBO marker）
  │
  ├─ 2. 计算源码哈希 + 组装 ShaderStageSet
  │
  ├─ 3. 解析纹理和颜色 (MaterialResolvePlan)
  │   ├─ tex0 (UNIT_TEX0=0)    → 主颜色贴图
  │   ├─ light (UNIT_LIGHT=1)  → 光照贴图/阴影贴图
  │   ├─ extra (UNIT_EXTRA=2)  → 额外纹理
  │   ├─ 颜色快照 (resolveColorSnapshot)
  │   └─ 自定义纹理槽位 (customImageSlots/customImageTextures，32 槽)
  │
  ├─ 4. 解析/复用静态管线状态 (StaticVariant，§6.5)
  │   └─ VkPipelineKey / VulkanPipeline / VkUboLayout / VkPushConstantLayout
  │      / PipelineDescriptorBindingPlan
  │
  ├─ 5. 构建 MaterialEntry 与 MaterialBatchKey（键含 §6.5 的四维指纹）
  │
  ├─ 6. 预热管线（未命中 StaticVariant 时才会触发编译+反射）
  │
  ├─ 7. 打包 UBO / push constant
  │   ├─ 快路径：UboPackPlan（字段 → Uniform 引用 / 偏移 / 写入策略）
  │   └─ 旧路径：UboDataPacker.writeValToFloatArray()（A-B 用）
  │
  └─ 8. 从对象池获取 DrawCmd 并填充（含 bindingPlan / shaderStages / profileTaskId）
```

**UboDataPacker** 负责将 jME3 Shader 中多种 Uniform 参数类型转换为 float[]：
- 浮点标量: `Float → float[1]`
- 向量: `Vector2f/3f/4f → float[2/3/4]`
- 颜色: `ColorRGBA → float[4]`
- 矩阵: `Matrix3f → float[9]`, `Matrix4f → float[16]`
- Buffer 类型: `FloatBuffer → float[]`, `IntBuffer → 转 float[]`
- 通过 `ParamBindingPlan` 查找参数名称对应的 UBO 偏移量写入

**ShaderSourceExtractor** 负责从 jME3 `Shader` 对象提取、缓存和预处理 GLSL 源码：
- 从 Shader 的 ShaderSource 列表中提取各阶段 GLSL 源码
- 按 `(Shader, stage)` 缓存，避免重复提取
- 注入变体宏 (`#define HAS_COLORMAP` 等) 到 `#version` 行之后

**UBO 参数名称归一化**:
```
PARAM_NAME_CACHE (ConcurrentHashMap)
  ├─ 将 "m_Color" / "G_WorldViewProjectionMatrix" 等归一化
  └─ 用于 O(1) 查找 ParamBindingPlan 中的绑定槽位
```

### 6.5 材质 / 静态管线状态缓存

`DrawCmdBuilder.build()` 里最贵的两步是：解析材质快照（`MaterialSnapshotKey` /
`MaterialResolvePlan` / `VkVariantKey` / sampler 槽位）和构建 `VkPipelineKey`
（转换整个 `RenderState`、克隆两个 `int[]`、哈希全部管线状态，随后还有 5 次
pipeline 相关的 HashMap 查找）。

早期实现用「上一次 draw」的单条缓存跳过它们，命中条件包含 `mesh == cachedMesh`
（对象身份）。jME 场景里每个 `Geometry` 都有自己的 `Mesh` 实例，所以这个缓存实际上
**永远不命中**：RTS 空场景 800 draw/帧时，JFR 采样有 39% 落在 `DrawCmdBuilder.build`，
而 OpenGL 后端 renderer 自身只占 7%。

现在分成两层，键全部是**值/组合**而不是「上一次 draw」：

| 层 | 键 | 缓存内容 |
|---|---|---|
| 材质条目 `MaterialEntry` | `(Shader 身份, tex0, light, extra, unit3..15 指纹)` | 着色器产物 `CachedShaderData`、材质快照、resolve plan、variant、三个 sampler、自定义纹理槽位、`MaterialBatchKey` |
| 管线变体 `StaticVariant` | `(renderState 值签名, frameBuffer, mesh 布局签名, alphaToCoverage)` | `VkPipelineKey` / `VulkanPipeline` / `VkUboLayout` / `VkPushConstantLayout` / `PipelineDescriptorBindingPlan` |

要点：

- **Shader 只是候选集，不是材质身份**。RTS 实测 204 个 `Material` 只对应 10 个
  `Shader`，所以 `MaterialEntry` 挂在 `IdentityHashMap<Shader, MaterialEntryList>`，
  再按纹理组合线性查找（每个 shader 通常 1~3 组）。
- **键必须与缓存数据一样宽**：首绘时解析的 sampler 槽位覆盖 binding plan 的全部单元
  （可到 16），而 jME 3.10 的 `TechniqueDef` 按 defines 共享 `Shader` 实例——只比
  tex0/light/extra（单元 0/1/2）会让仅 unit≥3 不同的材质串纹理、存活材质换 unit≥3
  纹理不生效（C4b 探针坐实，2026-11-29）。修复：`TextureFingerprint.fingerprint()`
  对快照的单元 3..15 做 identity-hash + 位置盐混合，作为键的第 4 个维度；指纹在
  `FrontendStateTracker.createSnapshot` 里随纹理数组拷贝一并算出（状态未变的快路径
  直接复用上次结果）。单测：`TextureFingerprintTest`。
- `renderState` 用 `renderStateSignature(rs)` 的 64 位值签名，因为每个 `Material`
  可能持有自己的 `RenderState` 实例（字段集合与 `VkPipelineKey.fromHashes` 一致）。
- `mesh` 用 `meshLayoutSignature(mesh)`：**图元拓扑 + 顶点属性集合 + 分量数**。
- 未命中时才走 `buildPipelineKey()`，并用复用的 `scratchComponentCounts` /
  `scratchLocations` 暂存数组，不再每 draw 分配 `int[16]×2`（`VkPipelineKey` 构造器
  内部会 clone，暂存数组可以安全复用）。
- 实例化绘制（`instanceData != null`）不参与管线变体缓存：`boundMask` 还会受实例
  缓冲影响。
- `MaterialEntry` 与整个 `VulkanPipeline`/UBO 布局都按材质常驻，`deleteShader()` 时移除。

**实测（RTS autostart，800 draw/帧，RTX 3070 Ti，1920×1080）**：

| 指标 | 修复前 | 修复后 |
|---|---|---|
| fps | 402 | 560~640 |
| 帧时间 | 2.45 ms | 1.55~1.78 ms |
| `pipelineResolve` 命中率 | — | **100.00%**（miss 仅 39 次冷启动） |

**正确性兜底**：`-Djme3.vulkan.debug.pipelineCacheVerify=true`
（`VkDebugFlags.PIPELINE_CACHE_VERIFY`）会在每次命中时重新构建完整 key 并断言相等。
`gpuSmoke` 用它跑过全部 45 个 demo（延迟渲染 / 地形 / 阴影 / 后处理 / MRT / cube RT）。

**可观测性**：`VulkanRuntimeStats.pipelineResolveHit/Miss` 累计命中与未命中次数，
`-Djme3.vulkan.stats=true` 退出时打印
`[stats] pipelineResolve: hit=… miss=… hitRate=…%`。命中率接近 100% 说明
「合并 5 次 pipeline 查找」已经不值得做。

**诊断 draw 组成**：`-Djme3.vulkan.debug.profiling=true` 每帧额外打印
`[profiling] passes=… meshes=[Mesh=…, Quad=…, Sphere=…]`，按 mesh 实现类统计 draw 数
（RTS 启动场景是 `Mesh≈790`，即 j3ui/文字几何体，`Quad≈23`，`Sphere≈3`）。

### 6.6 DrawCmd 对象池
`DrawCmd`、`ComputeCmd`、`CopyCmd` 均使用对象池模式，避免每帧大量 GC：

```
DrawCmd 对象池
  ├─ POOL = new DrawCmd[65536]
  ├─ acquire() → 从池中获取或创建新实例
  ├─ recycle() → 重置字段并归还到池中
  └─ isRenderable() → pipelineKey + mesh + shaderStages(VS+FS) 均有效

其他命令池
  ├─ ComputeCmd.POOL = 256
  └─ CopyCmd.POOL     = 64

DrawQueue 容量限制
  ├─ MAX_QUEUED_DRAWS  = 200,000 (draws + computes 合计)
  ├─ MAX_QUEUED_COPIES = 64
  └─ 超出时只丢弃并累计 [stats] dropped:（不改变控制流）
```

---

## 7. Vulkan 上下文与设备初始化

### 7.1 VkContext 初始化流程

`VkContext` 封装了 Vulkan 核心对象的创建与销毁。构造时接收 `debug` 参数控制是否启用调试功能。**设备选择逻辑已拆分至 `VkDeviceSelector`**，负责物理设备评分选择、扩展检查、队列族查找和深度格式探测。

设备选择默认按「独显 > 核显 > 其他」评分（不读取 Windows 的每应用 GPU 首选项）；设置 `-Djme3.vulkan.device=<索引|名称子串>`（或环境变量 `JME3_VULKAN_DEVICE`）可显式指定物理设备，匹配仍要求 graphics+present 队列族，未匹配到时记录 warning 并回退评分。选中结果通过 `VulkanRuntime.getDeviceName()` / `getDeviceLimits()` 暴露，供应用回显实际使用的 GPU。

```
VkContext.init(SdlWindow)
  │
  ├─ 1. 获取 SDL Vulkan 实例扩展
  │     └─ SDL_Vulkan_GetInstanceExtensions()
  │
  ├─ 2. 检查验证层可用性
  │     └─ VK_LAYER_KHRONOS_validation
  │
  ├─ 3. 检查调试扩展
  │     └─ VK_EXT_DEBUG_UTILS_EXTENSION_NAME
  │
  ├─ 4. 创建 VkInstance
  │     ├─ API 版本: VK_API_VERSION_1_2
  │     ├─ 应用名: "JME_Vulkan"
  │     └─ 引擎名: "jMonkeyEngine"
  │
  ├─ 5. 创建 Debug Messenger (可选)
  │     └─ 监听 ERROR + WARNING 级别
  │
  ├─ 6. 创建 VkSurface (通过 SDL_Vulkan_CreateSurface)
  │
  ├─ 7. 枚举物理设备
  │     └─ vkEnumeratePhysicalDevices()
  │
  ├─ 8. 检查设备扩展
  │     ├─ VK_KHR_swapchain (必需)
  │     └─ VK_KHR_dynamic_rendering (必需)
  │
  ├─ 9. 查询设备属性与限制
  │     ├─ 拷贝为 VulkanDeviceLimits（随后释放本地结构体）
  │     └─ minUniformBufferOffsetAlignment / maxSamplerAnisotropy /
  │        maxPushConstantsSize / sampleCounts / maxPerStageDescriptor*
  │
  ├─ 10. 查询并启用设备特性
  │      ├─ samplerAnisotropy（支持则启用）
  │      ├─ fillModeNonSolid（线框）/ wideLines（线宽 > 1）
  │      ├─ tessellationShader / geometryShader（支持则启用，§33.2.1）
  │      └─ dynamicRendering
  │
  ├─ 11. 选择队列族
  │      └─ 必须找到 graphics+present 统一队列族；只有 graphics 没有 present 时报错
  │
  ├─ 12. 创建逻辑设备
  │      ├─ 启用上述特性 + DynamicRendering
  │      └─ 启用 swapchain + dynamic_rendering 扩展
  │
  ├─ 13. 获取设备队列
  │
  ├─ 14. 验证 DynamicRendering 函数指针
  │      ├─ vkCmdBeginRenderingKHR / vkCmdBeginRendering
  │      └─ vkCmdEndRenderingKHR / vkCmdEndRendering
  │
  ├─ 15. 查询 surface 能力与 present mode 集合（启动日志打印四要素）
  │
  ├─ 16. 探测表面格式
  │      ├─ UNORM: B8G8R8A8_UNORM 或 R8G8B8A8_UNORM
  │      └─ SRGB:  B8G8R8A8_SRGB 或 R8G8B8A8_SRGB
  │
  ├─ 17. 选择深度格式
  │      └─ VkDeviceSelector.selectDepthFormat()（优先 D24S8 / D32）
  │
  ├─ 18. 创建 VkPipelineCache
  │      └─ VulkanPipelineCacheStore.open(vendorId, deviceId, pipelineCacheUUID)（§34.4）
  │
  ├─ 19. 创建 timestamp query pool（整帧耗时，§31.5）
  │
  └─ 20. 创建 VMA Allocator
         └─ vmaCreateAllocator()（vulkanApiVersion = VK_API_VERSION_1_2）
```

### 7.2 VkContext 核心字段

| 字段 | 类型 | 说明 |
|------|------|------|
| `instance` | `VkInstance` | Vulkan 实例 |
| `physicalDevice` | `VkPhysicalDevice` | 物理 GPU 设备 |
| `device` | `VkDevice` | 逻辑设备 |
| `queue` | `VkQueue` | 图形+呈现队列 |
| `surface` | `long` | 窗口表面 |
| `vmaAllocator` | `long` | VMA 内存分配器句柄 |
| `queueFamilyIndex` | `int` | 选中的队列族索引 |
| `colorFormatUnorm` / `colorSpaceUnorm` | `int` | UNORM 颜色格式与 colorspace（成对） |
| `colorFormatSrgb` / `colorSpaceSrgb` | `int` | sRGB 颜色格式与 colorspace（成对） |
| `depthFormat` | `int` | 深度缓冲格式（由设备探测，常用 D24S8 / D32_SFLOAT） |
| `deviceLimits` | `VulkanDeviceLimits` | 不可变设备能力快照（§33.1） |
| `pipelineCache` | `long` | `VkPipelineCache`（含磁盘载入的 blob） |
| `surfaceCaps` | `VkSurfaceCapabilitiesKHR` | surface 能力（extent/transform/usage） |
| `supportedPresentModes` | `int[]` | 驱动支持的 present mode 全集 |
| `samplerAnisotropyEnabled` / `fillModeNonSolidEnabled` / `wideLinesEnabled` | `boolean` | 已启用的可选特性 |
| `tessellationShaderEnabled` / `geometryShaderEnabled` | `boolean` | 用于 `Caps.TesselationShader` / `Caps.GeometryShader` |

---

## 8. 交换链管理

### 8.1 VulkanSwapchain 类

`VulkanSwapchain` (`swapchain/VulkanSwapchain.java`) 管理交换链的完整生命周期，
包括创建、参数配置、图像布局追踪、重建和销毁。内部维护每个交换链图像和深度缓冲的当前布局状态，
支持 UNORM/SRGB 双格式模式以及 FIFO/IMMEDIATE/MAILBOX 呈现模式选择（C5）。

### 8.2 创建参数（C5：全部对照 `VkSurfaceCapabilitiesKHR`）

surface caps 在 `VkContext.init()` 查询一次并记录启动日志
（`minImageCount / maxImageCount / currentTransform / supportedUsageFlags / presentModes`），
resize 路径另用 `querySurfaceExtentBounds()` 现查 extent 边界（见 §8.3）。

| 参数 | 值 | 说明 |
|------|-----|------|
| `minImageCount` | ≥ 驱动 `minImageCount`（可用 `-Djme3.vulkan.swapchainImages=N` 覆盖，下界钳制防 VUID-presentMode-02839；IMMEDIATE/MAILBOX 再钳 ≥2） | min+1 经同日 A/B 否决：present 2.811→2.767 ms（-1.6% < 20%），窗口化呈现成本不是图像饥饿 |
| `imageFormat` / `imageColorSpace` | 动态选择，成对匹配 | UNORM/SRGB 格式与各自 colorspace 取自同一 surface format 条目 |
| `imageUsage` | 请求值 ∩ `supportedUsageFlags` | 丢掉 TRANSFER_SRC/DST 时显式 WARNING（copy/readback 到主目标会失效） |
| `preTransform` | `currentTransform` | 非 IDENTITY（旋转屏）在启动日志标出；imageExtent/viewport 适配留待后续 |
| `compositeAlpha` | OPAQUE，缺失时回退 `supportedCompositeAlpha` 最低位 + WARNING | VUID-compositeAlpha-01280：必须是支持集合中的位（Android surface 可能仅 INHERIT） |
| `presentMode` | `-Djme3.vulkan.present=fifo\|mailbox\|immediate` 覆盖 > vsync→FIFO > IMMEDIATE→MAILBOX→FIFO | 回退链保证创建不因驱动缺模式而失败；实际选定值记入 stats（bench env-anchor 行打印） |
| `clipped` | VK_TRUE | 允许驱动裁剪窗口外内容 |

### 8.3 交换链重建（含 WSI extent 竞态防护）

当窗口大小变化或收到 `VK_ERROR_OUT_OF_DATE_KHR` 时触发重建：

```
VulkanRuntime.requestResize(w, h)
  └─ reshapeRequested.set(true)
      └─ FrameLoop 检测到标记 → lifecycle.recreateSwapchain()
          ├─ extent 边界检查（C5）：fbW×fbH 现查 surface 的 min/maxImageExtent，
          │   越界 ⇒ reshapeRequested 重新置位、推迟到下一帧——窗口 resize 后 SDL
          │   尺寸先于驱动 currentExtent 更新，立即重建会违反
          │   VUID-VkSwapchainCreateInfoKHR-pNext-07781（VulkanContextResizeTest 坐实）
          └─ swapchain.recreate(w, h, srgb)
              ├─ 销毁旧 ImageView / Depth / Swapchain
              ├─ 创建新 Swapchain（§8.2 参数）
              ├─ 获取新 Images + ImageViews
              └─ 创建新 Depth 资源
```

### 8.4 布局追踪

交换链维护每个图像和深度缓冲的当前布局状态：
- `imageLayouts[]`: 每个交换链图像的当前 VkImageLayout
- `depthLayout`: 深度缓冲的当前 VkImageLayout
- 初始值均为 `VK_IMAGE_LAYOUT_UNDEFINED`

---

## 9. 帧循环与同步机制

帧循环是整个 Vulkan 后端的核心调度系统，跨越 `VulkanContext` → `VulkanRuntime` → `VulkanRuntimeFrameLoop` → `VulkanFrameDriver` 四个层级。其设计目标是实现 CPU 与 GPU 的流水线并行，同时保证三者安全协作：**CPU 线程**（录制命令）、**GPU 图形队列**（执行渲染）和**呈现引擎**（显示到屏幕）。

### 9.1 架构分层概览

每帧的渲染是从 SDL3 窗口事件循环驱动到 Vulkan 提交的逐层委托过程：

```
VulkanContext.runLoop()           ← SDL3 事件循环驱动（每帧触发）
  │
  ├─ listener.update()                 ← jME3 引擎场景更新（应用逻辑）
  ├─ runtime.renderFrame(tpf, ...)     ← 运行时入口
  │   └─ frameLoop.renderFrame()       ← VulkanRuntimeFrameLoop
  │       ├─ 检查 reshapeRequested     ← 触发交换链重建
  │       ├─ 更新时间/角度             ← 动画驱动
  │       ├─ 构建 VulkanFrameInfo      ← 帧上下文数据包
  │       └─ frameDriver.renderOneFrame() ← VulkanFrameDriver（核心同步）
  │           ├─ 等待帧槽位 Fence      ← CPU/GPU 同步
  │           ├─ 获取交换链图像        ← vkAcquireNextImageKHR
  │           ├─ 录制命令缓冲区        ← recorder.recordFrame()
  │           ├─ 提交到 GPU 队列       ← vkQueueSubmit
  │           └─ 呈现到屏幕            ← vkQueuePresentKHR
  ├─ renderer.postFrame()              ← 帧后清理（DrawCmdBuilder.endDebugFrame）
  └─ FrameLimiter.sync(targetFramerate)        ← CPU 侧帧率限制
```

### 9.2 主循环入口 (`VulkanContext.runLoop()`)

**文件**: `window/VulkanContext.java`（`runLoop`）

主循环在 SDL3 窗口上下文中运行，每帧执行以下阶段：

| 阶段 | 方法 | 职责 |
|------|------|------|
| 0. 重启检查 | `needRestart` | 延迟到帧边界执行 `restartContext()`（§34.1） |
| 1. 事件轮询 | `pollSdlEvents(true)` | 先处理退出/resize，避免录一帧马上要重建 |
| 2. 场景更新 | `listener.update()` | jME3 引擎逐帧更新场景图、动画、物理等 |
| 3. Vulkan 渲染 | `runtime.renderFrame()` | 构建并提交所有渲染命令（见 §9.3-§9.4） |
| 4. 帧后处理 | `renderer.postFrame()` | 帧级清理（调试输出、统计收尾） |
| 5. 帧率限制 | `FrameLimiter.sync(targetFramerate)` | CPU 侧自适应睡眠/让步算法（见 §9.8） |
| 6. 事件轮询 | `pollSdlEvents(true)` | 帧末再排空一次事件 |

窗口 resize 事件通过 `reshapeRequested` 标记异步通知帧循环。`frameRate <= 0` 且
`!autoFlush` 时按 20 FPS 限制（与 jME `LwjglWindow` 的行为一致）。

### 9.3 运行时帧调度 (`VulkanRuntimeFrameLoop.renderFrame()`)

**文件**: `runtime/VulkanRuntimeFrameLoop.java`（`renderFrame`）

此层负责帧级协调，位于 `VulkanRuntime` 和 `VulkanFrameDriver` 之间：

```
renderFrame(tpf, recorder, clearColor)
  │
  ├─ 1. 空值检查 → s.vk 为空、cleaningUp 为 true 或 recorder 为空时跳过
  │
  ├─ 2. reshapeRequested 检查
  │     └─ AtomicBoolean.getAndSet(false) → 原子获取并清除
  │     └─ 若为 true → lifecycle.recreateSwapchain()
  │          └─ 重建交换链 + 深度缓冲 + 命令缓冲区（见 §9.7）
  │
  ├─ 3. 更新动画时间
  │     ├─ now = System.nanoTime()
  │     ├─ s.angle += (now - s.lastTimeNs) / 1E9f
  │     └─ s.lastTimeNs = now
  │
  ├─ 4. 帧缓冲尺寸检查
  │     └─ fbW ≤ 0 || fbH ≤ 0 → discardPendingDraws() 丢弃所有绘制命令，跳过渲染
  │
  ├─ 5. 构建 VulkanFrameInfo（帧上下文数据包，尺寸取 window.fbWidth()/fbHeight()）
  │
  └─ 6. FrameResult = frameDriver.renderOneFrame(commands, recorder, frameInfo)
        └─ NEEDS_SWAPCHAIN_RECREATE → 设置 reshapeRequested
```

**设计要点**:
- `reshapeRequested` 使用 `AtomicBoolean`，支持从 SDL 事件线程异步设置
- `cleaningUp` 原子标记防止关闭过程中继续驱动帧渲染
- 零尺寸帧缓冲（窗口最小化等场景）通过 `discardPendingDraws()` 安全丢弃，不触发 Vulkan 调用

### 9.4 核心帧驱动与同步机制 (`VulkanFrameDriver`)

**文件**: `render/VulkanFrameDriver.java`

这是帧循环的核心，管理所有 Vulkan 同步原语和执行 Acquire → Record → Submit → Present 的完整生命周期。

#### 9.4.1 同步资源

`VulkanFrameDriver` 维护两组按帧分配、以及两组按交换链图像分配的资源：

| 资源 | 数量 | 用途 | 信号方 | 等待方 |
|------|------|------|--------|--------|
| `acquireFence[]` | 2 | 交换链图像获取完成 | 呈现引擎（`vkAcquireNextImageKHR` 的 fence 参数） | CPU（acquire 后立即等待） |
| `inFlightFence[]` | 2 | 提交命令执行完成 | GPU 队列（Submit 时信号） | CPU（下帧同槽位开始时等待） |
| `renderFinishedSem[]` | N（=交换链图像数） | 渲染完成 | GPU 队列（Submit 时信号） | 呈现引擎（Present 时等待） |
| `imagesInFlight[]` | N | 该图像最近一次使用的帧 fence | - | CPU（Acquire 后检查） |

**初始化** (`VulkanFrameDriver.init()`): `inFlightFence` 以 `VK_FENCE_CREATE_SIGNALED_BIT`
创建，确保首帧无需等待；`acquireFence` 不带信号位。`renderFinishedSem` 与
`imagesInFlight` 由 `ensureSwapchainResources(imageCount)` 在交换链图像数变化时重建。

> 与旧版实现的差异（重要）：**acquire 不再使用二值信号量**。`vkAcquireNextImageKHR`
> 只信号 `acquireFence`，CPU 立刻 `vkWaitForFences` 等待图像真正可用；因此
> `vkQueueSubmit` 的 `waitSemaphoreCount = 0`。`renderFinishedSem` 也改为
> **每交换链图像一个**（而不是每帧一个），避免图像数 > FIF 时信号量被重复使用。

#### 9.4.2 完整帧步进流程

`renderOneFrame(commands, recorder, frameInfo)` 按以下严格顺序执行 10 步：

```
帧开始
  │
  ├── 步骤 1: CPU 等待帧槽位
  │   └─ vkWaitForFences(inFlightFence[frameIndex], timeout=Long.MAX_VALUE)
  │      └─ 上一帧在此槽位的 GPU 提交完全完成
  │      └─ 随后 runtime.collectGpuTimestamps(frameIndex)（该 slot 的 query 已可读）
  │
  ├── 步骤 2: 帧槽位开始
  │   ├─ runtime.setCurrentFrameSlot(frameIndex)
  │   └─ runtime.onFrameSlotBegin(frameIndex)
  │       ├─ deferredReleaseQueue.flushForFrame(frameIndex)  ← 延迟回收（§9.9）
  │       └─ frameDesc[frameIndex].beginFrame()              ← vkResetDescriptorPool
  │
  ├── 步骤 3: 获取交换链图像（host 同步）
  │   └─ result = vkAcquireNextImageKHR(swapchain, Long.MAX_VALUE,
  │             signalSemaphore=VK_NULL_HANDLE, fence=acquireFence[frameIndex])
  │      ├─ VK_ERROR_OUT_OF_DATE_KHR → 返回 NEEDS_SWAPCHAIN_RECREATE
  │      └─ VK_SUCCESS / VK_SUBOPTIMAL_KHR → 继续
  │   └─ vkWaitForFences(acquireFence[frameIndex]) + vkResetFences(...)
  │      └─ 之后的 Submit 无需再等待任何 acquire 信号量
  │
  ├── 步骤 4: 图像飞行中保护
  │   └─ ensureSwapchainResources(imageCount)
  │   └─ if imagesInFlight[imageIndex] != VK_NULL_HANDLE:
  │       └─ vkWaitForFences(imagesInFlight[imageIndex], Long.MAX_VALUE)
  │   └─ imagesInFlight[imageIndex] = currentFence
  │
  ├── 步骤 5: 重置 Fence
  │   └─ vkResetFences(currentFence)  → 从已信号恢复为未信号
  │
  ├── 步骤 6: 录制命令缓冲区
  │   ├─ cmd = commands.beginRecording(imageIndex)
  │   │   ├─ vkResetCommandBuffer(cmd, 0)
  │   │   └─ vkBeginCommandBuffer(cmd, ...)
  │   ├─ recorder.recordFrame(cmd, imageIndex, frameIndex, frameInfo)
  │   └─ commands.endRecording(imageIndex)
  │
  ├── 步骤 7: 提交到 GPU 队列
  │   └─ vkQueueSubmit(queue, VkSubmitInfo):
  │       ├─ waitSemaphoreCount: 0
  │       ├─ cmdBuffers:        [cmdBuffer]
  │       ├─ signalSemaphore:   renderFinishedSem[imageIndex]
  │       └─ fence:             inFlightFence[frameIndex]
  │   └─ runtime.markGpuTimestampsSubmitted(frameIndex)
  │
  ├── 步骤 8: 呈现到屏幕
  │   └─ result = vkQueuePresentKHR(queue, VkPresentInfoKHR):
  │       ├─ waitSemaphore: renderFinishedSem[imageIndex]
  │       ├─ swapchains:    [swapchain]
  │       └─ imageIndices:  [imageIndex]
  │       ├─ VK_SUCCESS → 正常呈现
  │       ├─ VK_SUBOPTIMAL_KHR → 标记需要重建
  │       └─ VK_ERROR_OUT_OF_DATE_KHR → 标记需要重建
  │
  ├── 步骤 9: 帧槽位轮转 + 阶段计时
  │   ├─ stats.onFrameStages(wait, acquire, record, submit, present, total)
  │   └─ frameIndex = (frameIndex + 1) % MAX_FRAMES_IN_FLIGHT
  │
  └── 步骤 10: 返回状态
      └─ Acquire/Present 为 OUT_OF_DATE 或 SUBOPTIMAL → NEEDS_SWAPCHAIN_RECREATE，否则 OK
```

### 9.5 同步原语详解

#### 9.5.1 Fence（围栏）—— CPU 与 GPU 之间的同步

Fence 是 CPU 可等待的 GPU 信号。帧循环中使用三类 Fence：

**`inFlightFence[2]`** — 帧槽位 Fence：
- **目的**: 限制 CPU 领先 GPU 的帧数（FIF=2 时最多领先 1 帧）
- **信号方**: GPU 在 `vkQueueSubmit` 完成时
- **等待方**: CPU 在下一次使用同一槽位时（步骤 1）
- **设计原理**: 在 FIF=2 下，`frameIndex` 在 0↔1 交替。当 `frameIndex=0` 在第 N 帧提交后，第 N+1 帧使用 slot 1，第 N+2 帧回到 slot 0。此时 `inFlightFence[0]` 要么已由 GPU 完成并处于信号态（正常情况），要么 CPU 阻塞等待（GPU 落后 == 达到流水线深度上限）

**`acquireFence[2]`** — 图像获取 Fence：
- **目的**: 让 CPU 以同步语义等待 `vkAcquireNextImageKHR` 完成
- **信号方**: 呈现引擎（`vkAcquireNextImageKHR` 的 fence 参数）
- **等待方**: CPU 在 acquire 返回后**立即** `vkWaitForFences`
- **结果**: Submit 不再需要等待 acquire 信号量，`waitSemaphoreCount = 0`；代价是 CPU 侧多一次 fence 等待（`[stats] frame ... acquire=` 可测）

**`imagesInFlight[]`** — 交换链图像 Fence：
- **目的**: 防止对某个交换链图像的复用冲突（交换链图像数量可能 ≥ FIF）
- **信号方**: GPU 在 `vkQueueSubmit` 完成时（复用 `inFlightFence` 句柄）
- **等待方**: CPU 在 `vkAcquireNextImageKHR` 返回同一 `imageIndex` 时（步骤 4）
- **场景**: 即使 slot 0 空闲，若 `vkAcquireNextImageKHR` 返回了 slot 1 提交正在使用的图像，仍需等待该图像释放

#### 9.5.2 Semaphore（信号量）—— GPU 与 GPU 之间的同步

Semaphore 仅在 GPU 端传递信号，CPU 无法查询/等待。当前实现只有一条信号链：

```
Submit 提交命令
    │ (GPU 执行渲染 → 信号 renderFinishedSem[imageIndex])
    ▼
Present 呈现图像
    │ (呈现引擎等待 renderFinishedSem[imageIndex] → 显示到屏幕)
    ▼
```

**`renderFinishedSem[N]`** — 渲染完成信号量（N = 交换链图像数）：
- **信号方**: GPU 提交的命令全部执行完毕（`vkQueueSubmit` 的 `pSignalSemaphores`）
- **等待方**: Vulkan 呈现引擎（`vkQueuePresentKHR` 的 `pWaitSemaphores`）
- **为什么按图像而非按帧**: 图像数可能大于 FIF；按图像分配保证同一信号量不会在
  上一次 present 尚未消费前被下一次 submit 再次 signal（VUID-semaphore 复用冲突）
- **作用**: 确保显示引擎在渲染完全完成之前不会开始扫描出图像

#### 9.5.3 为什么需要这些同步原语？

| 同步点 | 方向 | 若无此同步... |
|--------|------|---------------|
| `inFlightFence` | CPU ← GPU | CPU 可能提交帧速度远超 GPU，导致命令池/UBO/描述符池无限增长甚至覆盖在使用中的数据 |
| `acquireFence` | CPU ← 呈现引擎 | CPU 可能在图像尚不可用时开始录制/提交（本实现选择 host 同步而非 GPU 信号量等待） |
| `imagesInFlight` | CPU ← GPU | `vkAcquireNextImageKHR` 可能返回仍在被上一帧渲染使用的图像，产生渲染撕裂 |
| `renderFinishedSem` | 呈现引擎 ← GPU | 呈现引擎可能在渲染完成前就开始扫描图像到屏幕，产生视觉撕裂 |

### 9.6 CPU-GPU 并行时间线

以下展示 `MAX_FRAMES_IN_FLIGHT = 2` 下的完整流水线时序：

```
时间轴 →

槽位 0: ─────────────────────────────────────────────────────────
        [CPU: WaitFence0]  [CPU: Record]            [CPU: WaitFence0]
                                                          │
        [GPU:               Acquire0→Submit0→Present0    │
              ─────────────────═══════════════════════    │
                            渲染执行中 (Frame N)           │  Fence0 信号
                                                          │
        ═══════════════════════════════════════════════════

槽位 1: ─────────────────────────────────────────────────────────
              [CPU: WaitFence1]  [CPU: Record]            [CPU: WaitFence1]
                                                                  │
              [GPU:               Acquire1→Submit1→Present1       │
                    ─────────────────══════════════════════════   │
                                  渲染执行中 (Frame N+1)           │  Fence1 信号
                                                                  │
        ═══════════════════════════════════════════════════════════

帧 N:    ├─ CPU 录制  ├─ GPU 渲染 (与 N+1 CPU 录制重叠) ──────┤
帧 N+1:               ├─ CPU 录制  ├─ GPU 渲染 (与 N+2 CPU 录制重叠) ──────┤

图例:  [CPU: xxx] = CPU 线程活动    ═══ = GPU 执行    --- = 空闲/等待
```

**关键观察**:
- FIF=2 时 CPU 最多领先 GPU 1 帧。当 CPU 完成 Frame N+1 的录制回到 slot 0 时（Frame N+2），必须等待 Frame N 的 GPU 渲染完成
- GPU 渲染 Frame N 的同时，CPU 在录制 Frame N+1 的命令 — **实现了 CPU/GPU 流水线重叠**
- 若 GPU 比 CPU 快（常用场景），`inFlightFence` 在步骤 1 立即返回（已信号态），无等待开销

### 9.7 交换链重建流程

交换链重建在整个帧循环中有三条参与路径：

#### 9.7.1 触发条件

| 来源 | 触发条件 | 传递方式 |
|------|----------|----------|
| SDL 窗口 resize 事件 | 用户拖拽窗口/全屏切换 | `VulkanRuntime.requestResize()` → `reshapeRequested.set(true)` |
| `VulkanFrameDriver` 返回 | `vkAcquireNextImageKHR` 返回 `VK_ERROR_OUT_OF_DATE_KHR` | `FrameResult.NEEDS_SWAPCHAIN_RECREATE` |
| `VulkanFrameDriver` 返回 | `vkQueuePresentKHR` 返回 `VK_ERROR_OUT_OF_DATE_KHR` 或 `VK_SUBOPTIMAL_KHR` | `FrameResult.NEEDS_SWAPCHAIN_RECREATE` |
| `VulkanFrameDriver` 返回 | `vkAcquireNextImageKHR` 返回 `VK_SUBOPTIMAL_KHR` | `FrameResult.NEEDS_SWAPCHAIN_RECREATE` |

**注意**: `VK_SUBOPTIMAL_KHR` 表示图像仍然可用但交换链属性已不匹配（如窗口尺寸变化但呈现引擎仍可接受当前图像）。当前实现将此也视为重建条件，确保始终使用最佳配置。

#### 9.7.2 重建执行 (`VulkanRuntimeLifecycle.recreateSwapchain()`)

**文件**: `runtime/VulkanRuntimeLifecycle.java`（`recreateSwapchain`）

```
recreateSwapchain()
  │
  ├─ 获取窗口帧缓冲尺寸 → 若为零则设置 reshapeRequested 并返回
  │
  ├─ 现查 surface extent 边界（C5）→ 越界则 reshapeRequested 重新置位、推迟到下一帧
  │
  ├─ renderTargetManager.recreate(fbW, fbH, sRGB)
  │   ├─ 销毁旧 VkImageView（交换链图像视图）
  │   ├─ 销毁旧深度资源 (VkImage + VkImageView + VkDeviceMemory)
  │   ├─ 销毁旧 VkSwapchainKHR
  │   ├─ 创建新 VkSwapchainKHR（按当前窗口尺寸）
  │   ├─ 获取新交换链图像
  │   ├─ 创建新 VkImageView
  │   └─ 创建新深度缓冲资源
  │
  ├─ refreshDefaultPassKey() → 重新解析主窗口 MSAA 采样数（resolveMainSamples）
  ├─ pipelineManager.setDefaultPassKey(defaultPassKey)
  │
  └─ commands.ensureForSwapchain(swapchain.getImageCount())
      └─ 若图像数量变化 → 销毁旧命令池 + 创建新命令池 + 分配新命令缓冲区
```

**与帧循环的交互**:
- 重建在帧循环内部触发（步骤 6 返回后），而非异步线程
- 重建后，当前帧的 Acquire/Submit/Present 已因错误跳过，下一帧将使用新的交换链正常渲染
- `VulkanCommands.ensureForSwapchain()` 确保命令缓冲区数量匹配新交换链的图像数量

### 9.8 帧率控制与 Vsync 模式

帧率控制分为两个独立层次：**GPU 侧呈现模式**和 **CPU 侧帧率限制**。

#### 9.8.1 GPU 侧 — VkPresentMode

**文件**: `swapchain/VulkanSwapchain.java` + `context/VkContext.choosePresentMode()`

| jME3 `vsync` | Vulkan 呈现模式 | 行为 |
|---------------|-------------------|------|
| `true` | `VK_PRESENT_MODE_FIFO_KHR` | 等待垂直同步 (VBlank)；无撕裂；最大帧率 = 显示器刷新率 |
| `false` | `VK_PRESENT_MODE_IMMEDIATE_KHR` | 立即呈现；可能产生撕裂；帧率不受显示器限制 |
| `false`（IMMEDIATE 不支持） | `VK_PRESENT_MODE_MAILBOX_KHR` | 不撕裂但丢弃旧帧；帧率不受显示器限制 |
| `false`（两者都不支持） | `VK_PRESENT_MODE_FIFO_KHR` | 回退到 vsync 行为 |

显式覆盖：`-Djme3.vulkan.present=fifo|mailbox|immediate`。请求的模式不受支持时打
WARNING 并回到默认链；实际选中的模式在启动日志与 `[stats] frame ... images=` 行可查。

`VK_PRESENT_MODE_FIFO_KHR` 为 Vulkan 规范要求的唯一必须支持的呈现模式。当 vsync 开启时，`vkQueuePresentKHR` 内部会阻塞直到 VBlank，队列深度由驱动决定（通常为 2-3 帧）。

#### 9.8.2 CPU 侧 — FrameLimiter.sync()

**文件**: `util/FrameLimiter.java`

`FrameLimiter.sync()` 是独立于 GPU 同步的 CPU 帧率限制器，在 `VulkanContext.runLoop()` 末尾调用。它采用自适应两步策略：

```
阶段 1: 睡眠 (Thread.sleep)
  ├─ 循环 sleep(1ms) 直到剩余时间 < 平均睡眠耗时
  └─ 自适应学习: sleepDurations 追踪每次 sleep 的实际耗时

阶段 2: 让步 (Thread.yield)
  ├─ 循环 Thread.yield() 直到剩余时间 < 平均让步耗时
  └─ 自适应学习: yieldDurations 追踪每次 yield 的实际耗时

调度下一帧:
  └─ nextFrame = max(nextFrame + 1/fps, currentTime)
     └─ 避免长时间暂停后的突发追赶
```

**与 GPU 同步的关系**:
- `FrameLimiter.sync()` 仅在 CPU 过快地到达帧末尾时提供额外的 CPU 侧延迟
- 若 GPU 较慢（`vkWaitForFences` 已花费大量时间），`FrameLimiter.sync()` 可能无需等待（剩余时间已 ≤ 0）
- 若 GPU 较快（Fence 立即可用），`FrameLimiter.sync()` 以 CPU 睡眠方式限制帧率，避免空转消耗

#### 9.8.3 Vsync 与目标帧率的组合场景

| vsync | targetFramerate | 实际帧率限制 | 行为 |
|-------|-----------------|-------------|------|
| `true` | 0 (无限) | 显示器刷新率 | 仅 GPU 侧 FIFO 限帧 |
| `true` | 60 | min(60, 刷新率) | FIFO + CPU 睡眠双重限帧 |
| `false` | 0 | 无限制 | 全速运行（可能极高 FPS） |
| `false` | 60 | 60 FPS | 仅 CPU 侧 FrameLimiter.sync(60) 限帧 |

### 9.9 延迟释放

当应用层请求销毁 GPU 资源（如 `deleteShader()`、`deleteFrameBuffer()`、Mesh 更新时环形槽扩容/重建产生的旧 VBO）
时，资源不能立即销毁——GPU 可能正在上一帧的渲染中使用它。
`VulkanDeferredReleaseQueue` 通过帧槽位桶架构在 `onFrameSlotBegin()` 中安全释放资源，
保证 GPU 使用周期已结束。详见 [§25 延迟释放队列](#25-延迟释放队列)。

---

## 10. 命令缓冲管理

### 10.1 DrawExecutor 状态缓存优化

`DrawExecutor` 在执行绘制命令时缓存上次绑定的状态，避免冗余的 Vulkan API 调用：

```
DrawExecutor
  ├─ lastPipelineKey: VkPipelineKey       ← 上次绑定的管线键（通过 equals 比较）
  ├─ lastBoundSets: long[]                ← 上次绑定的描述符集句柄（管线切换时重置）
  ├─ lastBindResult: DescriptorBindResult ← 快路径命中的同一对象，跳过重复绑定
  ├─ viewportState: ViewportScissorState  ← 视口/裁剪状态管理器
  │
  └─ executeList(cmd, stack, frameIndex, frame, list, w, h)
      ├─ 对每个 DrawCmd:
      │   ├─ 视口/裁剪 → viewportState.apply*(cmd, ...)  ← Y 轴翻转 + 状态去重
      │   ├─ profileBegin? → vkCmdWriteTimestamp(TOP_OF_PIPE)
      │   ├─ 合并分支（仅 autoInstance + unionIsInstanceSsbo，§37）
      │   ├─ 管线变化? → vkCmdBindPipeline() + resetLastBoundSetsForPipeline()
      │   ├─ 分配/写入 Per-Draw UBO（或 push constant）
      │   ├─ 绑定 DescriptorSets → vkCmdBindDescriptorSets 或 SparseSetBinder
      │   ├─ 绑定 Vertex/Index Buffers
      │   └─ vkCmdDraw() / vkCmdDrawIndexed()
      └─ 每帧重置: ViewportScissorState.reset() + DescriptorSetBinder.beginFrame()
```

**优化效果**:
- `ViewportScissorState`: 缓存视口/裁剪矩形状态，仅在变化时发出 Vulkan 命令；Y 轴坐标翻转（Vulkan 原点在左下）
- 管线级缓存: `lastPipelineKey.equals(dc.pipelineKey)` 比较，相同管线跳过 `vkCmdBindPipeline()`
- `lastBoundSets`: 管线切换时清零，新管线强制重新绑定；同管线内由 `SparseSetBinder` 按窗口拆分绑定
- **绑定结果身份复用**（§14.2c）：`DefaultDescriptorSetBinder` 快路径命中时返回同一个
  `DescriptorBindResult`，`DrawExecutor` 据此完全跳过 `vkCmdBindDescriptorSets`
- 配合 DrawQueue 的排序策略（先按管线哈希排序），最大化状态复用

### 10.2 VulkanCommands

`VulkanCommands` 管理命令池 (VkCommandPool) 和命令缓冲区 (VkCommandBuffer) 的完整生命周期：

```
VulkanCommands
  ├─ commandPool: long              ← 命令池句柄
  ├─ drawCmds: VkCommandBuffer[]    ← 每个交换链图像对应一个命令缓冲区
  │
  ├─ init()                         ← 创建命令池
  ├─ ensureForSwapchain(imageCount) ← 确保命令缓冲区数量匹配交换链
  │   └─ 数量变化时销毁并重建命令池（简单安全策略）
  ├─ beginRecording(imageIndex)     ← 重置并开始录制
  ├─ endRecording(imageIndex)       ← 结束录制
  └─ destroy()                      ← 销毁命令池
```

### 10.3 命令池配置

| 参数 | 值 | 说明 |
|------|-----|------|
| `queueFamilyIndex` | 图形队列族 | 命令池绑定到图形队列 |
| `flags` | `RESET_COMMAND_BUFFER_BIT` | 允许单独重置命令缓冲区 |
| `level` | `PRIMARY` | 主命令缓冲区 |

### 10.4 与交换链重建的配合

当交换链重建导致图像数量变化时，`VulkanCommands.ensureForSwapchain()` 会：
1. 销毁旧命令池（隐式释放所有命令缓冲区）
2. 创建新命令池
3. 按新图像数量分配命令缓冲区数组

### 10.5 DefaultFrameRecorder 录制顺序

`DefaultFrameRecorder.recordFrame()` 按以下严格顺序录制一帧的所有 Vulkan 命令（**每个渲染目标一个 pass**，不再是单个全局 pass）：

```
recordFrame(cmd, swapchainIndex, frameIndex, frame)
  │
  ├─ 1. 帧级重置
  │     ├─ stats.beginFrame()
  │     ├─ frame.descriptors.beginFrame(frameIndex)   ← 重置 per-frame 描述符池
  │     └─ drawExecutor.beginFrame(frameIndex)        ← 清空绑定/视口缓存
  │
  ├─ 2. 按渲染目标切分并排序 DrawQueue
  │     └─ drawQueue.precomputeAndSort(frame)
  │         ├─ 目标 (FrameBuffer, layer/level) 变化 → 新 RenderPass
  │         ├─ opaque 按 sortKey 升序；transparent 保持提交顺序
  │         └─ 统计 profile task 首/末 draw
  │
  ├─ 3. 整帧 GPU 时间戳 begin（frame slot）
  │     └─ GpuTaskProfiler.beginFrame() + markProfileTasks()
  │
  ├─ 4. 执行计算命令（所有 pass 之前）
  │     └─ drawExecutor.executeComputeList()
  │         ├─ 存储图像 → GENERAL
  │         ├─ 绑定 ComputePipeline / DescriptorSets / push constants
  │         ├─ vkCmdDispatch()
  │         └─ 存储图像 → SHADER_READ_ONLY_OPTIMAL
  │
  ├─ 5. 对每个非空 RenderPass:
  │     ├─ beginPass():
  │     │   ├─ 布局转换颜色/深度附件
  │     │   ├─ 主窗口 MSAA? → 附件指向 per-slot MSAA 纹理
  │     │   ├─ vkCmdBeginRenderingKHR()
  │     │   └─ 按 pass.flag 清除颜色/深度/模板
  │     ├─ executeList(pass.opaque)        ← 排序后
  │     ├─ executeList(pass.transparent)   ← 原始顺序
  │     ├─ vkCmdEndRenderingKHR()
  │     └─ endPass():
  │         ├─ 离屏 MRT: 逐个附件 MSAA resolve
  │         └─ 主窗口 MSAA: resolveToSwapchain()
  │             （MSAA → TRANSFER_SRC，交换链 → TRANSFER_DST，vkCmdResolveImage，再恢复）
  │
  ├─ 6. 执行 FrameBuffer 拷贝命令
  │     └─ drawExecutor.executeCopyList()
  │         ├─ MSAA: vkCmdResolveImage()
  │         └─ 非 MSAA: vkCmdBlitImage()
  │
  ├─ 7. 交换链图像 → PRESENT_SRC_KHR
  │
  └─ 8. 整帧 GPU 时间戳 end + drawQueue.clear()
```

---

## 11. 着色器编译与 SPIR-V 反射

### 11.1 着色器编译管线

```
GLSL 源码 (String)
    │
    ├─ ShadercUtil.glslToSpirvFromString()   ← Shaderc 编译工具（从 VKUtil 拆分）
    │   └─ Shaderc 编译
    │       ├─ 输入: GLSL 源码 + Stage
    │       ├─ 预处理: 剥离原始 #version 指令, 前置 #version 450
    │       ├─ 目标环境: shaderc_target_env_vulkan / shaderc_env_version_vulkan_1_2
    │       ├─ 目标 SPIR-V: shaderc_spirv_version_1_4
    │       ├─ 优化级别: shaderc_optimization_level_zero (保留变量名用于反射)
    │       └─ 输出: SPIR-V 二进制 (ByteBuffer)
    │
    ├─ vkCreateShaderModule(spirv)
    │   └─ 创建 VkShaderModule 句柄
    │
    └─ ShaderArtifact 封装
        ├─ module: long (VkShaderModule 句柄)
        ├─ spirv: ByteBuffer (SPIR-V 字节码只读副本)
        ├─ sourceHash: int (GLSL 源码哈希, 用于去重和缓存)
        └─ stage: int (VK_SHADER_STAGE_*)
```

**ShadercUtil 关键配置**:
| 参数 | 值 | 说明 |
|------|-----|------|
| 目标环境 | `shaderc_target_env_vulkan` | Vulkan 着色器 |
| 环境版本 | `shaderc_env_version_vulkan_1_2` | Vulkan 1.2 |
| SPIR-V 版本 | `shaderc_spirv_version_1_4` | SPIR-V 1.4 |
| 优化级别 | `shaderc_optimization_level_zero` | 无优化（保留变量名用于反射） |
| 前置版本 | `#version 450` | 自动注入替换原始 #version |

**GLSL 源码预处理**: 剥离用户原始 `#version` 指令，统一替换为 `#version 450`。
确保所有 GLSL 源码在 Vulkan 环境下正确编译。

### 11.2 VulkanShaders 缓存机制

```java
// 缓存键: (stage << 32) ^ glslHashCode
Map<Long, ShaderArtifact> shaderCache

// 查询流程:
getOrCreateArtifactFromRawGlsl(glsl, stage, debugName)
  ├─ 计算 key = (stage << 32) ^ glsl.hashCode()
  ├─ 查进程内 shaderCache → 命中则直接返回
  ├─ SpirvDiskCache.load(stage, glsl) → 命中则直接 createModule（跳过编译）
  └─ 未命中:
      ├─ ShadercUtil.glslToSpirvFromString(glsl, debugName, stage)
      ├─ cloneDirect(spirv) → 保存只读副本
      ├─ SpirvDiskCache.save(stage, glsl, spirv)
      ├─ createModule(spirv) → 创建 VkShaderModule
      ├─ 创建 ShaderArtifact
      └─ 存入 shaderCache
```

### 11.3 SPIR-V 反射系统

`SpirvReflector` 使用 SPIRV-Cross (spvc) 库解析着色器二进制，内部通过 `SpirvStageParser` 解析每个阶段的 SPIR-V，再由 `BindingMerger` 合并五个图形阶段（VS/TCS/TES/GS/FS）的结果：

```
SPIR-V 字节码
    │
    ├─ spvc_context_create()
    ├─ spvc_context_parse_spirv() → IR 语法树
    ├─ spvc_context_create_compiler(BACKEND_NONE)
    ├─ spvc_compiler_create_shader_resources()
    │
    ├─ 提取 UNIFORM_BUFFER → "UNIFORM_BUFFER_DYNAMIC"
    ├─ 提取 SAMPLED_IMAGE → "COMBINED_IMAGE_SAMPLER"
    ├─ 提取 SEPARATE_IMAGE → "COMBINED_IMAGE_SAMPLER"
    ├─ 提取 STORAGE_BUFFER → "STORAGE_BUFFER"
    ├─ 提取 STORAGE_IMAGE → "STORAGE_IMAGE"
    ├─ 提取 PUSH_CONSTANT → 计算大小
    ├─ 提取 UBO 成员 → 名称/偏移量/大小
    └─ 提取 STAGE_INPUT (仅顶点着色器) → location/名称/分量数
    │
    ├─ spvc_context_destroy()
    │
    └─ VkReflectionResult
        ├─ mergedBindings: DescriptorBinding[] (合并多阶段)
        ├─ uboMembers: UboMember[] (去重)
        ├─ pushConstantRanges: PushConstantRangeInfo[]
        └─ stageInputs: StageInput[] (仅顶点阶段)
```

### 11.4 反射结果数据结构

**DescriptorBinding**:
| 字段 | 类型 | 说明 |
|------|------|------|
| `set` | `int` | Descriptor Set 索引 |
| `binding` | `int` | Set 内的 Binding 索引 |
| `type` | `String` | 资源类型 (UNIFORM_BUFFER_DYNAMIC / COMBINED_IMAGE_SAMPLER / STORAGE_BUFFER / STORAGE_IMAGE) |
| `stageFlags` | `int` | 着色器阶段标志 (VERTEX \| TESS \| GEOM \| FRAGMENT) |
| `name` | `String` | 变量名称 |
| `descriptorCount` | `int` | 数组长度（`sampler2D m_Tex[4]` → 4；非数组为 1） |

**UboMember**:
| 字段 | 类型 | 说明 |
|------|------|------|
| `blockName` | `String` | UBO 块名称 |
| `memberName` | `String` | 成员变量名 |
| `offset` | `int` | 绝对字节偏移量 (含块基址) |
| `size` | `int` | 成员大小 (字节) |

**StageInput**:
| 字段 | 类型 | 说明 |
|------|------|------|
| `location` | `int` | layout(location = X) |
| `name` | `String` | 变量名 |
| `components` | `int` | 向量分量数 |
| `baseType` | `int` | 基础类型 ID |

**PushConstantMember**（`VulkanShaderNormalizer` 分区后由 `VkPushConstantLayout` 使用）:
| 字段 | 说明 |
|------|------|
| `blockName` / `memberName` | push constant 块名与成员名 |
| `offset` / `size` | 块内字节偏移与大小 |
| 总大小 | 超过 `maxPushConstantsSize`（或含数组）时退回 UBO 路径（§14.2b） |

### 11.5 绑定合并策略

当顶点着色器和片元着色器引用相同的 `(set, binding, type)` 时：
- 合并为单个 `DescriptorBinding`
- `stageFlags` 进行按位或 (`|`) 合并
- 确保同一个 Descriptor 绑定只创建一次 SetLayout

---

## 12. 管线状态管理

### 12.1 VkPipelineKey

`VkPipelineKey` 是管线状态的唯一标识，包含所有影响 VkGraphicsPipeline 创建的参数：

| 字段 | 类型 | 说明 |
|------|------|------|
| `shaderKey` | `VkShaderKey` | 五阶段 hash 组合 + `VkVariantKey` |
| `passKey` | `PassKey` | 渲染通道（颜色格式数组/深度格式/采样数） |
| `cullMode` | `int` | Vulkan 剔除模式 (VK_CULL_MODE_*) |
| `depthTest` / `depthWrite` | `boolean` | 深度测试/写入（直接来自 `RenderState`；无深度附件时管线侧强制关闭） |
| `depthCompareOp` | `int` | 深度比较操作 (VK_COMPARE_OP_*) |
| `colorWrite` | `boolean` | 颜色写掩码（false → 只写深度，阴影图用） |
| `polyOffsetEnabled` / `polyOffsetFactor` / `polyOffsetUnits` | `boolean` / `float` | 多边形偏移（`depthBias*`） |
| `topology` | `Mesh.Mode` | 图元拓扑（`Patch` → `PATCH_LIST`） |
| `patchControlPoints` | `int` | TCS/TES 的 patch 控制点数；非 patch 拓扑为 0 |
| `blendMode` | `RenderState.BlendMode` | 混合模式（Off 时 `blendEnable=false`） |
| `blendSrcRgb` / `blendDstRgb` / `blendSrcAlpha` / `blendDstAlpha` | `RenderState.BlendFunc` | 颜色/Alpha 的源/目标混合因子 |
| `blendEquation` / `blendEquationAlpha` | `RenderState.BlendEquation[Alpha]` | 混合方程 |
| `vertexLayoutMask` | `long` | 顶点类型位掩码（每 bit 对应 VertexBuffer.Type） |
| `vertexBoundMask` | `long` | 实际由 mesh 提供的属性位（未提供者用 stride=0 常量绑定） |
| `vertexComponentCounts` | `int[]` | 每种顶点类型的分量数 |
| `vertexLocations` | `int[]` | 每种顶点类型的 shader location |
| `stencil` | `StencilState` | 模板测试（前后面的 fail/depthFail/pass/func/ref/mask） |
| `wireframe` | `boolean` | 线框模式（需要设备 `fillModeNonSolid`） |
| `lineWidth` | `float` | 线宽（设备无 `wideLines` 时强制 1.0） |
| `alphaToCoverage` | `boolean` | Alpha To Coverage 开关 |

`activeTypes()` 方法: 从 `vertexLayoutMask` 位掩码中提取所有启用类型的 ordinal 数组，
并在对象内缓存结果（避免 `DrawExecutor` 每 draw 分配 `int[]`）。

### 12.2 图形管线创建参数

`VulkanPipeline.createGraphicsPipeline()` 从 `VkPipelineKey` 构建完整的 `VkGraphicsPipelineCreateInfo`：

```
VkGraphicsPipelineCreateInfo
  ├─ pNext: VkPipelineRenderingCreateInfoKHR (Dynamic Rendering)
  │   ├─ colorAttachmentCount / pColorAttachmentFormats（PassKey 颜色数组）
  │   └─ depthAttachmentFormat / stencilAttachmentFormat
  │       （stencilAttachmentFormat = 有模板位时同深度格式，否则 UNDEFINED）
  ├─ stages: [VERTEX, TCS?, TES?, GEOM?, FRAGMENT] (ShaderModule + "main")
  ├─ pTessellationState: patchControlPoints（仅 TCS/TES 存在时）
  ├─ vertexInputState:
  │   ├─ bindingDescriptions: 每个属性一个 binding；stride = 分量数*4；
  │   │   `Type.InstanceData` → VK_VERTEX_INPUT_RATE_INSTANCE
  │   └─ attributeDescriptions: >vec4（如 mat4）拆成连续多条，offset 以 16B 递增；
  │       mesh 未提供的属性用 stride=0 常量绑定（默认 (0,0,0,1)）
  ├─ inputAssembly:
  │   ├─ topology 来自 key.topology（Patch → PATCH_LIST）
  │   └─ primitiveRestartEnable: 仅 LineStrip/TriangleStrip/Fan 为 true
  ├─ viewportState: viewportCount=1, scissorCount=1 (动态)
  ├─ rasterizationState:
  │   ├─ lineWidth = key.lineWidth（无 wideLines 特性时 1.0，且不小于 1.0）
  │   ├─ cullMode: 来自 key.cullMode
  │   ├─ frontFace: VK_FRONT_FACE_COUNTER_CLOCKWISE (jME3 默认)
  │   ├─ polygonMode: wireframe ? LINE : FILL（wireframe 需要 fillModeNonSolid）
  │   └─ depthBiasEnable/Factor/Slope: 来自 polygonOffset
  ├─ multisampleState:
  │   ├─ rasterizationSamples: 来自 passKey.samples
  │   └─ alphaToCoverageEnable: 来自 key.alphaToCoverage
  ├─ depthStencilState:
  │   ├─ depthTestEnable = hasDepth && key.depthTest
  │   ├─ depthWriteEnable = hasDepth && key.depthWrite
  │   ├─ depthCompareOp: 来自 key.depthCompareOp
  │   ├─ stencilTestEnable: key.stencil.enabled && 深度格式含模板位
  │   └─ 前/后面 stencil op/func/compareMask/writeMask/reference
  ├─ colorBlendState:
  │   ├─ colorWriteMask: key.colorWrite ? RGBA : 0
  │   ├─ blendEnable = key.blendMode != Off
  │   ├─ src/dst 因子与 color/alpha 方程来自 key.blend*
  │   └─ 逻辑操作为默认（未启用）
  ├─ dynamicState: VIEWPORT, SCISSOR
  ├─ layout: PipelineLayout (含 DescriptorSetLayouts + PushConstants)
  └─ renderPass: VK_NULL_HANDLE (Dynamic Rendering 不需要)
```

**五阶段图形管线**：`ShaderStageSet` 保存 VS/TCS/TES/GS/FS 的源码与 hash；`VulkanPipeline`
按实际存在的 stage 动态创建 2~5 个 `VkPipelineShaderStageCreateInfo`。TCS/TES 必须成对，
且 mesh 必须是 `Mesh.Mode.Patch`；`VkPipelineTessellationStateCreateInfo.patchControlPoints`
来自 `mesh.getPatchVertexCount()`。几何着色器（GS）是可选阶段，MoltenVK/Metal 不支持，
因此 macOS 上不会声明 `Caps.GeometryShader`。

**Blend 映射**（直接使用 jME `RenderState` 的因子/方程，`BlendMode.Off` 关闭混合）：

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
`VK_BLEND_OP_*`；`BlendEquationAlpha` 未指定时继承颜色方程。

**深度比较操作映射**:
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

**剔除模式映射**:
| jME3 FaceCullMode | Vulkan VkCullModeFlags |
|-------------------|-----------------------|
| Off | VK_CULL_MODE_NONE |
| Back | VK_CULL_MODE_BACK_BIT |
| Front | VK_CULL_MODE_FRONT_BIT |
| FrontAndBack | VK_CULL_MODE_FRONT_BIT \| VK_CULL_MODE_BACK_BIT |

### 12.3 PassKey

`PassKey` 封装渲染通道的格式配置：

| 字段 | 说明 |
|------|------|
| `colorFormats[]` / `colorCount` | 每个颜色附件的格式与数量（MRT） |
| `depthFormat` | 深度附件格式（`VK_FORMAT_UNDEFINED` = 无深度） |
| `samples` | 多重采样数 |

`PassKey.getColorFormat(i)` 按附件索引取格式；主窗口 MSAA 与离屏 FBO 的采样数都走
`PassKey.samples`，因此管线随 `rasterizationSamples` 自动区分（§35.5）。

### 12.4 管线缓存

`VulkanPipelineManager` 以 `VkPipelineKey` 为键缓存已创建的管线：
- 相同参数的绘制调用复用同一个 VkPipeline
- 避免重复编译着色器和创建管线对象

### 12.5 VulkanPipelineManager 多缓存架构

`VulkanPipelineManager` 内部维护多个独立缓存，并通过 `PipelineLayoutFactory` 和 `BindingPlanBuilder` 协作：

```
VulkanPipelineManager
  │
  ├─ pipelineCache: Map<VkPipelineKey, VulkanPipeline>
  │   └─ 图形管线缓存（VkPipeline 句柄）
  │
  ├─ computePipelineCache: Map<VkComputePipelineKey, VulkanPipeline>
  │   └─ 计算管线缓存
  │
  ├─ layoutFactory: PipelineLayoutFactory
  │   ├─ layoutCache: Map<VkPipelineLayoutSignature, Long>
  │   │   └─ 管线布局缓存（相同布局签名共享 PipelineLayout）
  │   └─ descriptorSetLayoutCache: Map<SetLayoutSignature, Long>
  │       └─ 描述符集布局缓存（绑定签名去重）
  │
  ├─ vertexResolver: VertexLayoutResolver
  │   └─ cache: Map<(vertHash<<32)|fragHash, VkVertexInputInfo>
  │
  ├─ pipelineBindingPlanCache / computeBindingPlanCache
  │   └─ PipelineDescriptorBindingPlan（BindingPlanBuilder 构建）
  ├─ pipelineParamPlanCache
  │   └─ ParamBindingPlan
  ├─ pipelineUboLayoutCache / computeUboLayoutCache
  │   └─ VkUboLayout（含 push constant 裁剪后的成员）
  └─ pipelinePushConstantLayoutCache / pipelinePushConstantSize / pipelineHasPushConstants
      └─ VkPushConstantLayout 与查询快路径
```

**管线创建协作文档**:

```
getOrCreatePipeline(key)
  ├─ 1. 按 key 查 pipelineCache → 命中返回
  ├─ 2. 编译/获取 ShaderArtifact
  ├─ 3. SPIR-V 反射 → VkReflectionResult
  ├─ 4. PipelineLayoutFactory:
  │   ├─ 构建 VkPipelineLayoutSignature
  │   ├─ buildSetLayoutsForSignature() → long[] descriptorSetLayouts
  │   └─ createPipelineLayoutWithPushConstants() → pipelineLayout
  ├─ 5. VertexLayoutResolver: 构建 VkVertexInputInfo
  ├─ 6. BindingPlanBuilder:
  │   ├─ buildParamBindingPlan() → ParamBindingPlan
  │   └─ buildPipelineBindingPlan() → PipelineDescriptorBindingPlan
  ├─ 7. new VulkanPipeline() + pipeline.init()
  └─ 8. 存入 pipelineCache
```

### 12.6 PipelineLayoutFactory

`PipelineLayoutFactory` 负责创建和缓存 `VkDescriptorSetLayout` 和 `VkPipelineLayout`：

**描述符集布局创建**:
```
getOrCreateDescriptorSetLayout(setIndex, bindings):
  ├─ 按 SetLayoutSignature (绑定列表) 查缓存
  ├─ 未命中：
  │   ├─ 构建 VkDescriptorSetLayoutBinding[] (binding/descriptorType/count/stageFlags)
  │   └─ vkCreateDescriptorSetLayout()
  └─ 存入 descriptorSetLayoutCache
```

**管线布局创建**:
```
createPipelineLayoutWithPushConstants(sig, setLayouts[]):
  ├─ 构建 VkPipelineLayoutCreateInfo
  ├─ 若 sig.pushConstants 非空 → 构建 VkPushConstantRange[] (offset/size/stageFlags)
  └─ vkCreatePipelineLayout()
```

**描述符类型字符串→Vulkan 枚举映射**:
| 字符串 | VkDescriptorType |
|--------|-----------------|
| `UNIFORM_BUFFER_DYNAMIC` | `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC` |
| `UNIFORM_BUFFER` | `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER` |
| `STORAGE_BUFFER` | `VK_DESCRIPTOR_TYPE_STORAGE_BUFFER` |
| `STORAGE_IMAGE` | `VK_DESCRIPTOR_TYPE_STORAGE_IMAGE` |
| `COMBINED_IMAGE_SAMPLER` | `VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER` |

### 12.7 顶点输入映射与 VertexLayoutResolver

`VertexLayoutResolver` 将 SPIR-V 反射出的 `StageInput.name` 归一化（去掉 `in` / `a_` /
`a` / `m_` / `m` 前缀，转小写）后映射到 jME3 的 `VertexBuffer.Type`：

| GLSL 输入名称（归一化后） | jME3 VertexBuffer.Type |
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

映射失败的名字会被忽略（该 location 不会进入顶点输入描述）。`buildVertexInputInfo()`：
- 提取每个 stageInput 的 location、名称、分量数
- 按 location 升序排序（保证 VS 输入顺序稳定）
- 将分量数转换为 `VkFormat`（1→R32_SFLOAT, 2→R32G32_SFLOAT, 3→R32G32B32_SFLOAT, 4→R32G32B32A32_SFLOAT）
- 布局缓存的键是 `(vertHash, fragHash)`，不是 shader 对象

### 12.8 着色器变体系统

**VkVariantKey** 控制着色器变体开关，影响 Shader Adapter 注入的 `#define` 宏：

| 字段 | 类型 | 说明 |
|------|------|------|
| `hasColorMap` | `boolean` | 是否有颜色贴图（注入 `#define HAS_COLORMAP`） |
| `hasColor` | `boolean` | 是否有顶点颜色（注入 `#define HAS_COLOR`） |
| `hasLightMap` | `boolean` | 是否有光照贴图（注入 `#define HAS_LIGHTMAP`） |

**VkShaderKey** = `(vertHash, tescHash, teseHash, geomHash, fragHash, variant)` —— 着色器组合的唯一标识
（不存在的阶段 hash 为 0；旧 3 参构造器等价于 `(vert, 0, 0, 0, frag, variant)`）

---

## 13. 描述符绑定系统

### 13.1 架构概览

描述符绑定系统采用**计划驱动 (Plan-Driven)** 架构。其核心逻辑是：**反射 $\rightarrow$ 计划 $\rightarrow$ 解析 $\rightarrow$ 绑定**。
系统根据 SPIR-V 反射结果自动构建绑定计划，并按资源更新频率（语义）执行分层缓存，以最大程度减少 `vkUpdateDescriptorSets` 的调用次数。

```
┌───────────────────────────────────────────────────────────────┐
│                   DescriptorSetBinder (接口)                     │
│   bindForDraw() / bindForCompute() → DescriptorBindResult      │
└───────────────────────────┬───────────────────────────────────┘
                            │
┌───────────────────────────▼───────────────────────────────────┐
│                   DefaultDescriptorSetBinder                    │
│  ├─ PipelineDescriptorBindingPlan (反射构建的绑定计划)          │
│  ├─ PlanDrivenSetResolver (按计划解析并写入描述符)              │
│  │   ├─ 按帧隔离的 MaterialSet 缓存                            │
│  │   └─ 按帧隔离的 FrameSet 缓存                               │
│  ├─ FrameSetCache (帧级描述符缓存)                              │
│  └─ HighFrequencySetProvider (高频集提供者, 可选)               │
└───────────────────────────────────────────────────────────────┘
```

### 13.2 缓存分层策略

描述符绑定按 **CacheClass** 分为四个缓存生命周期：

| 缓存类 | 说明 | 筛选规则 | 生命周期 |
|--------|------|----------|----------|
| `MATERIAL` | 含 SAMPLED_IMAGE 的 Set | 存在纹理采样器绑定 | 按帧隔离，同帧同材质复用 |
| `PER_FRAME` | 含动态 UBO / SSBO 的 Set | 存在 dynamic/ubo/per-draw 绑定 | 每帧重置 |
| `PER_DRAW` | 不参与缓存的 Set | 保留枚举位；当前 `chooseCacheClass()` 只产出 MATERIAL / PER_FRAME / NONE | 每次绘制重新分配写入 |
| `NONE` | 空 Set | 无绑定 | 不参与缓存 |

**缓存分类判定逻辑** (`BindingPlanBuilder.chooseCacheClass()`):
1. 若 Set 包含 `DescriptorKind.SAMPLER` → **MATERIAL**（最高优先级）
2. 若 Set 包含 dynamic 绑定 或 UBO / STORAGE_BUFFER / STORAGE_IMAGE → **PER_FRAME**
3. 否则 → **NONE**

### 13.3 绑定流程

```
DrawExecutor.execute(cmd, drawCmd, frameIndex):
  │
  ├─ 获取 Pipeline 的 PipelineDescriptorBindingPlan
  │   └─ 由 VkReflectionManager 缓存，BindingPlanBuilder 构建
  │
  ├─ DescriptorSetBinder.bindForDraw(DescriptorBindRequest)
  │   │
  │   ├─ 遍历计划中的每个 SetBindingPlan
  │   │
  │   ├─ PlanDrivenSetResolver.resolveAndWriteSet():
  │   │   ├─ CacheClass.MATERIAL ?
  │   │   │   └─ 查按帧隔离的 materialCache[frameIndex]
  │   │   │       ├─ 命中 (MaterialSetKey) → 直接返回
  │   │   │       └─ 未命中 → alloc + write → 缓存
  │   │   ├─ CacheClass.PER_FRAME ?
  │   │   │   └─ 查按帧隔离的 frameCache[frameIndex]
  │   │   │       ├─ 命中 (FrameSetKey) → 直接返回
  │   │   │       └─ 未命中 → alloc + write → 缓存
  │   │   └─ CacheClass.PER_DRAW / NONE ?
  │   │       └─ allocDescriptorSet + write (不缓存)
  │   │
  │   └─ 构建 DescriptorBindResult (稀疏 Set 索引 + 动态偏移)
  │
  ├─ SparseSetBinder.bindSparseDescriptorSets()
  │   └─ 按连续 Set 编号窗口拆分后调用 vkCmdBindDescriptorSets
  ├─ vkCmdPushConstants(cmd, pushConstantData)
  └─ vkCmdDraw / vkCmdDrawIndexed
```

### 13.4 计划驱动集解析 (PlanDrivenSetResolver)

`PlanDrivenSetResolver` 是描述符绑定的核心执行器，负责按绑定计划解析并写入描述符集：

**按帧隔离的缓存设计**:
```
PlanDrivenSetResolver
  ├─ materialCacheByFrame: Map<Integer, Map<MaterialSetKey, Long>>
  │   └─ 每个帧槽位独立的材质缓存 Map
  └─ frameCache: Map<Integer, Map<FrameSetKey, Long>>
      └─ 每个帧槽位独立的帧级缓存 Map
```

**帧开始时 (beginFrame)**:
1. 强制清空当前帧的旧句柄（底层 Pool 刚被重置，旧句柄变为野指针）
2. 清理历史冗余键（保留当前帧和上一帧，防止内存泄漏）

**MaterialSetKey** 包含: `setLayout + pipelineHash + views[] + samplers[]`
**FrameSetKey** 包含: `frameIndex + setLayout + pipelineHash + objectId + extraTexId`

**写入操作按描述符类型分发**:

| 描述符类型 | 处理方法 | 数据来源 |
|-----------|----------|----------|
| `SAMPLER` (COMBINED_IMAGE_SAMPLER) | `writeSamplerBinding()` | pickTexture() + getOrCreateVkTexture |
| `UNIFORM_BUFFER`（dynamic） | `writeBufferBinding()` | perDrawUboHandle + UboLayout 偏移/范围 |
| `STORAGE_BUFFER` | `writeStorageBufferBinding()` | drawCmd.ssbos[binding] 或 computeCmd.ssbos |
| `STORAGE_IMAGE` | `writeStorageImageBinding()` | drawCmd.images[binding] 或 computeCmd.images |

### 13.5 纹理选择策略 (pickTexture)

`PlanDrivenSetResolver.pickTexture()` 按优先级选择纹理：

1. **自定义纹理槽位** (`DrawCmd.customImageSlots[]` + `customImageTextures[]`): 遍历最多 32 个自定义绑定，
   匹配 (set, binding)。**命中插槽即以插槽为准**：即使纹理为 `null` 也不回退到 tex0，
   否则 NormalMap/SpecularMap 等缺失时会错误地绑定到 diffuse 贴图
2. **主颜色贴图** (`DrawCmd.jmeTex0Snapshot`): 若未使用 whiteTex0 回退，返回 tex0

采样器句柄优先复用 `DrawCmd.tex0/light/extraSamplerSnapshot`（避免每 draw 新建
`VkSamplerKey` 查表），其余走 `runtime.getOrCreateSampler()`。

### 13.6 稀疏描述符集绑定 (SparseSetBinder)

`SparseSetBinder` 处理 Vulkan 中非连续的描述符集绑定：

```
SparseSetBinder.bindSparseDescriptorSets():
  ├─ 若无 setIndices (连续绑定) → 一次性 vkCmdBindDescriptorSets
  └─ 若有 setIndices (稀疏绑定):
      ├─ 按连续 set 编号拆分为多个窗口 (window)
      │   e.g. sets [0,1,3,4] → win0:[0,1], win1:[3,4]
      ├─ 逐窗口分配动态偏移量
      └─ 逐窗口调用 vkCmdBindDescriptorSets
```

### 13.7 帧级描述符池 (VulkanFrameDescriptors)

每帧开始时，对应帧槽位的 `VulkanFrameDescriptors` 执行 `beginFrame()`：
- 重置 DescriptorPool (`vkResetDescriptorPool`)，释放上一帧分配的所有 DescriptorSet
- 保留最近 16 个池 (`MAX_POOL_RETAIN_COUNT`)，销毁超出数量的旧池
- 当池容量不足时自动创建新池（容量翻倍策略）

**描述符池类型配置**:

| 描述符类型 | 数量公式 | 说明 |
|-----------|---------|------|
| `UNIFORM_BUFFER_DYNAMIC` | `max(maxSets*4, 4096)` | 动态 UBO |
| `COMBINED_IMAGE_SAMPLER` | `max(maxCombinedImageSamplers, maxSets*8)` | 纹理采样器 |
| `STORAGE_BUFFER` | `max(maxSets, 512)` | 存储缓冲（SSBO） |
| `STORAGE_IMAGE` | `max(maxSets, 512)` | 存储图像 |
| `STORAGE_BUFFER_DYNAMIC` | `max(maxSets*4, 4096)` | autoInstance 的实例 SSBO（§37） |

### 13.8 描述符类型分类 (DescriptorKind)

`BindingPlanEntry.DescriptorKind.of(descriptorType)` 在**反射阶段**把描述符类型字符串解析成
枚举一次，绘制期全部是整数/枚举比较：

| `DescriptorKind` | 判定规则 | 典型场景 |
|------|----------|----------|
| `UNIFORM_BUFFER` | 类型含 `UNIFORM_BUFFER` | per-draw UBO / 应用 UBO |
| `SAMPLER` | 类型含 `COMBINED_IMAGE_SAMPLER` / `SAMPLED_IMAGE` / `SEPARATE_IMAGE` | 所有纹理采样器 |
| `STORAGE_BUFFER` | 类型含 `STORAGE_BUFFER` | SSBO |
| `STORAGE_IMAGE` | 类型含 `STORAGE_IMAGE` | Compute/存储图像 |
| `OTHER` | 其他 | 保留 |

`BindingPlanEntry.kind` 与 `SetBindingPlan.samplerBindings|uniformBufferBindings|hasDynamic`
是绘制期唯一的分类依据；不再有 `ResourceSemantic` 字符串分类（已删除）。

### 13.9 缓存分类 (CacheClass)

见 [§13.2 缓存分层策略](#132-缓存分层策略)，此处不再赘述。

### 13.10 BindingPlanBuilder

`BindingPlanBuilder` 从 `VkReflectionResult` 构建两个绑定计划：

**1. ParamBindingPlan**: 用于前端快速定位贴图/UBO 槽位
```
buildParamBindingPlan(rr):
  ├─ 遍历 descriptorBindings:
  │   ├─ COMBINED_IMAGE_SAMPLER → setTextureSlot() + samplerByName
  │   └─ UNIFORM_BUFFER → setUboSlot()
  └─ 按 set 记录最小 binding 索引的槽位
```

**2. PipelineDescriptorBindingPlan**: 用于描述符集绑定的详细计划
```
buildPipelineBindingPlan(rr):
  ├─ 按 set 分组 BindingPlanEntry（descriptorType 字符串 → DescriptorKind 一次解析）
  ├─ 按 binding 升序排列
  ├─ 为每个 set 判定 CacheClass
  └─ 收集所有 dynamic 绑定 → dynamicOrder
```

### 13.11 性能优化：动态偏移 (Dynamic Offsets)

对于逐物体更新的 UBO 数据（如 WVP 矩阵），系统不为每个物体创建独立的 `VkDescriptorSet`，而是使用 `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC`。
- **原理**: 在 `vkCmdBindDescriptorSets` 调用时传入 `pDynamicOffsets` 数组。
- **优势**: 描述符集在材质级别或帧级别一次性绑定，之后仅通过改变一个 64 位偏移量即可切换物体的 Uniform 数据。
- **复杂度**: 将更新复杂度从 $O(\text{ObjectCount})$ 降低至 $O(1)$（仅需一次绑定 + 偏移量传递）。

### 13.12 绑定请求与结果

**DescriptorBindRequest** (池化请求对象):
```java
// 单次绘制的描述符绑定请求
pipeline, drawCmd/computeCmd, frameIndex,
perDrawUboHandle/range, dynamicOffset,
objectId, extraTexId, pipelineHash
```

**DescriptorBindResult** (绑定结果):
```java
// 支持稀疏绑定（非连续 Set 索引）
sets[], setIndices[], dynamicOffsets[], dynamicOffsetSetIndices[], firstSet
```

---

## 14. UBO 系统与 Uniform 数据传递

### 14.1 架构概览

Vulkan 后端使用 **Per-Draw 动态 UBO** 方案传递 Uniform 数据，替代 OpenGL 的 `glUniform` 调用。
该方案利用 **VMA 持久映射 (Persistent Mapping)** 内存，实现零延迟 CPU 写入，并通过 `VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC` 结合 `dynamicOffset` 在绑定时动态偏移，将原本 $O(\text{ObjectCount})$ 的描述符更新开销降低至 $O(1)$。

```
VulkanDescriptors (Per-Draw UBO 管理器)
  ├─ ubo: VkBuffer                  ← 持久映射的大 UBO 缓冲区
  ├─ uboMappedPointer: long         ← VMA 持久映射指针（避免反复 map/unmap）
  ├─ headBytes[]: int               ← 每帧槽位的分配游标
  │
  ├─ init(whiteTex)                 ← 创建 UBO 并持久映射
  ├─ beginFrame(frameIndex)         ← 重置分配游标
  ├─ allocPerDraw(frameIndex, size) ← 分配一次绘制的 UBO 切片
  ├─ writePerDraw(frameIndex, offset, data, ...) ← 写入 Uniform 数据
  └─ destroy()                      ← 解除映射并销毁
```

### 14.2 VkUboLayout (UBO 内存布局蓝图)

`VkUboLayout` 充当 "翻译字典"，记录 Shader 中每个 Uniform 变量在 UBO 内存块中的确切位置和大小：

```
VkUboLayout
  ├─ fields: UboField[]             ← 所有 Uniform 变量的元数据
  │   ├─ name: String               ← 变量名（如 "g_WorldViewProjectionMatrix"）
  │   ├─ offset: int                ← 字节偏移量
  │   └─ size: int                  ← 字节大小
  ├─ sliceSize: int                 ← 对齐后的 UBO 切片总大小
  ├─ offResolution: int             ← "g_Resolution" 偏移量（O(1) 快速访问）
  └─ offTime: int                   ← "g_Time" 偏移量（O(1) 快速访问）
```

**创建流程**:
```
SPIR-V 反射结果 (VkReflectionResult)
  └─ VkUboLayout.fromReflection(rr)
      ├─ 遍历 rr.uboMembers → 记录每个变量的 name/offset/size
      ├─ 缓存高频变量偏移量 (g_Resolution, g_Time)
      ├─ 计算最大内存边界 → 向上对齐到 256 字节
      └─ 若无 WVP 矩阵 → 切片仍按 256 字节对齐（反射不可用时返回 empty 布局，§14.5）
```

### 14.2b VkPushConstantLayout (per-object push constant 布局)

`VulkanShaderNormalizer` 会把 jME 的 per-object uniform（`g_WorldViewProjectionMatrix`、
`g_WorldMatrix`、`g_NormalMatrix` 等，且必须真的被 shader 引用）从合并 UBO 挪到
`layout(push_constant) uniform VkPerObject { ... };` 里；`VkPushConstantLayout` 记录该块的
成员偏移与总大小（同样来自 `rr.pushConstantMembers` 反射，见 `SpirvStageParser`）。

效果：UBO 只剩每帧/每材质常量，同一材质的连续绘制可以复用同一个 UBO 切片和同一次
描述符集绑定，每次绘制只需 `vkCmdPushConstants` + `vkCmdDrawIndexed`。
整组 per-object 数据超过设备 `maxPushConstantsSize`（或含数组）时自动退回 UBO 路径。

该路径由 `-Djme3.vulkan.pushConstants=true` 开启，**默认关闭**：实测（RTX 3070 Ti，
1000 draw）打开后帧时间略差（2.63 ms vs 2.55 ms）——因为 UBO 打包仍是按字段全量写，
push constant 只是多了一次打包 + `vkCmdPushConstants`；等 per-object 字段与静态字段真正
分离存储之后再评估默认开启。
开启时 shader 缓存 key 会带上 push constant 预算，避免开关切换命中旧缓存。

### 14.2c 每 draw 快速路径（描述符绑定 / UBO 打包）

1000 个同材质小物体的 draw 基准里，CPU 侧提交成本的大头是「每 draw 重建描述符绑定结果」
与「每 draw 重新打包整个 union UBO」。现在两处都有“状态未变就跳过”的快路径：

- `DefaultDescriptorSetBinder.bindForDraw`：同一帧内 pipeline key 相同、材质输入
  （`jmeTex0Snapshot` / `jmeLightSnapshot` / `jmeExtraSnapshot` + `customImageTextures`）
  相同、且没有应用级 UBO/SSBO/storage image 时，直接复用上一次解析出的
  `DescriptorBindResult`，只把 per-draw dynamic offset 盖写进去，跳过
  `MaterialSetKey` 构建（字符串大写 + HashMap 查找）。
  只有真正重新解析时才创建新的 `DescriptorBindResult`；快路径命中时对象身份不变，
  `DrawExecutor` 据此跳过重复的 `vkCmdBindDescriptorSets`。
- `BindingPlanEntry.kind` 与 `SetBindingPlan.samplerBindings|uniformBufferBindings|hasDynamic`：
  descriptorType 字符串在反射阶段只解析一次，绘制期全部是整数比较。
- `DrawCmdBuilder.packUboForDraw` + `UboPackPlan`：字段 → `Uniform` 引用、
  字段在 `float[]` 里的偏移、写入策略（mat4/mat3/vec4/color/vec3/vec2/float/int/bool）
  都按 (layout, shader) 预计算，绘制期只做「取值 + switch 展开写 float」，
  不再每字段走 `UboDataPacker.writeUboField` 的 instanceof 链（该方法 725 字节，
  不会被内联）。`-Djme3.vulkan.disableFastUboPack=true` 可退回旧路径做 A/B。

实测（RTX 3070 Ti，1280x720，vsync off，draw 模式 1000 个盒子，统计 1500 帧）：
帧时间中位数 **2.22-2.26 ms → 1.60-1.70 ms**（约 -30%）。JFR 里
`DefaultDescriptorSetBinder` 0.375 → 0.018 ms/帧，`FrameRecorder` 0.69 → 0.09 ms/帧，
`DrawExecutor.executeList` 0.62 → 0.06 ms/帧。之后再砍掉三处每 draw 查表：绑定器直接用
构建期缓存好的 `DrawCmd.bindingPlan`（不再查 HashMap）、`VkPipelineKey.activeTypes()`
缓存结果（原来 `DrawExecutor.drawMesh` 每 draw 分配一个 `int[]`）、`DrawExecutor` 复用
单个 `DescriptorBindRequest`（不再走 `synchronized` 对象池）。
GPU 时间不变（~0.1 ms）；后端剩余自耗时几乎只剩 `packUboForDraw`（~0.13 ms/帧），
其余大头都在 jME 前端（`Material.render`）与几何排序（`ListSort`）。

### 14.2d union UBO 只保留被引用的成员

`VulkanShaderNormalizer` 合并两个 stage 的 uniform 之后，会用 `isReferenced`（词边界匹配，
与 push constant 分区用的是同一个判定）把**声明了但没人引用**的成员从 union UBO 里剔掉：
glslang 不会裁剪未使用的 global uniform，而 `Common/ShaderLib/*.glsl` 为每个可选特性都声明了
`g_WorldMatrix` / `g_NormalMatrix` 等。整块被裁空时会原样保留（GLSL 不允许空块，而且
per-draw UBO 的绑定/切片链路依赖块存在）。

实测（`-Djme3.vulkan.dumpUboLayout=true` 打印每个 pipeline 的成员）：

| 材质 | 裁剪前 | 裁剪后 | per-draw 切片 |
|------|--------|--------|---------------|
| `Unshaded.j3md` | 10 成员 | **3**（`g_WorldViewProjectionMatrix` / `m_Color` / `m_PointSize`） | 512 B → **256 B** |
| `Lighting.j3md` | 16 成员 | 10 | 512 B |

1000 draw 基线下 `packUboForDraw` 从 0.283 ms/帧 降到 0.205 ms/帧，帧时间中位数
1.80 → 1.70 ms。剩下的 ~0.2 ms 已经不是“写多少个字段”的问题，而是每个 `DrawCmd` 自带
`float[1024]` 的访问局部性（1000 个 4 KB 数组散在 4 MB 内存里，每帧只写其中 256 B）——
下一步应该把 per-draw UBO 改成**每帧一块连续 arena**（或者干脆直接写映射后的 ring buffer）。

改动 adapter / 归一化逻辑后必须同时 bump `ShaderAdapterDiskCache` 与 `SpirvDiskCache` 的
`SCHEMA_VERSION`（当前 **5**），否则会命中旧的适配结果；清掉
`%LOCALAPPDATA%\jme3-vulkan\adapter\adapter-v5-*` 也能强制重建。

### 14.3 Per-Draw UBO 内存布局

```
┌──────────────────────────────────────────────────────────────┐
│              VulkanDescriptors UBO 缓冲区                      │
│                                                              │
│  Frame 0                          Frame 1                    │
│  ┌──────────┬──────────┬─────┐   ┌──────────┬──────────┬───┐│
│  │ Draw 0   │ Draw 1   │ ... │   │ Draw 0   │ Draw 1   │...││
│  │ (256B)   │ (256B)   │     │   │ (256B)   │ (256B)   │   ││
│  └──────────┴──────────┴─────┘   └──────────┴──────────┴───┘│
│  ↑ headBytes[0]=0               ↑ headBytes[1]=0            │
│                                                              │
│  每个切片包含:                                                 │
│  ├─ g_WorldViewProjectionMatrix (64B, offset=0)              │
│  ├─ m_Color (16B)                                            │
│  ├─ g_Resolution (16B) ← 自动填充 framebuffer 尺寸            │
│  ├─ g_Time (16B)       ← jME Time 世界参数（无绑定时用经过时间兜底）│
│  └─ 其他自定义 Uniform 变量                                    │
└──────────────────────────────────────────────────────────────┘
```

### 14.3b `g_Time` / `g_Resolution` 的语义

- `g_Time` 就是 jME 的世界参数 `Time`：`Material.render()` →
  `RenderManager.updateUniformBindings()` → `UniformBindingManager.newFrame()`，
  值是 `Timer.getTimeInSeconds()`（**从应用启动算起**）。
  `DrawCmdBuilder.packUboForDraw()` 已经把它打进 `uboData`；`DrawCmd.timeFromJme`
  为 `true` 时 `VulkanDescriptors.writePerDraw()` **不再覆盖**它，与 GL 后端完全同源。
- 只有材质没把 `Time` 写进 `WorldParameters`（`g_Time` 没有
  `UniformBinding.Time`）时才兜底：值取 `VulkanRuntime.getElapsedSeconds()`
  （后端 init 起算的经过秒数）；push-constant 形式的 Time 用同一来源。
- **不要再用 `System.nanoTime()*1e-9` 当 `g_Time`**：那是「开机时长」（实测可达
  2.4e5 s），float32 精度只剩 0.015 s 以上。程序化着色器把它当噪声坐标时，
  坐标一旦超过 2^24，`n` 与 `n+1` 会舍入成同一个 float，插值/细节整体塌掉——
  RTS 主菜单的 `Shaders/StarrySky` 就是这么变淡、星点变钝、且外观随开机时长漂移的。

### 14.4 关键参数

| 参数 | 值 | 说明 |
|------|-----|------|
| `PER_FRAME_MAX_DRAWS` | 8192 | 每帧最大绘制次数（超出时 `allocPerDraw` 抛 UBO overflow，进入 `[stats] dropped:`） |
| `DEFAULT_PER_DRAW_ALIGNMENT` | 256 | UBO 切片对齐（minUniformBufferOffsetAlignment） |
| `DEFAULT_PER_DRAW_SLICE_SIZE` | 4096 | 默认切片大小 |

**运行时调整**:
- `setPerDrawAlignment(alignment)`: 根据设备 `minUniformBufferOffsetAlignment` 动态调整对齐
- `ensurePerDrawSliceSizeAtLeast(requiredSliceSize)`: 当反射发现 UBO 布局超过默认大小时自动扩容
- UBO 缓冲区总大小 = `framesInFlight * PER_FRAME_MAX_DRAWS * perDrawSliceSize`
- `allocPerDraw(frameIndex, size)` 返回的是带帧基址偏移的**绝对地址**，供 VMA 直接映射写入

### 14.5 兜底布局 (empty)

早先的硬编码 `fixedStage1` 布局已删除。现在反射不可用（或
`s.forceFixedUboLayout = true`）时，`VulkanRuntimeFacade.getPipelineUboLayout()`
返回 `VkUboLayout.empty()`：

- `fields` 为空、`offResolution/offTime = -1`
- `sliceSize` 仍按 256 字节对齐，保证 per-draw 切片与动态偏移合法
- UBO 写入为空操作；所有 per-object 数据都不再被推送

这个路径只用于诊断（强制固定布局 / 管线管理器尚未初始化），正常渲染始终走
`VkUboLayout.fromReflection()`。

---

## 15. 资源管理系统

### 15.1 资源管理器总览

| 管理器 | 职责 | 缓存键 |
|--------|------|--------|
| `VulkanMeshManager` | 网格 VBO/IBO 管理 | `IdentityHashMap<Mesh, VkMeshGpu>` |
| `VulkanTextureManager` | 纹理 Image/ImageView 管理 | `WeakHashMap<Texture, VkTexture>` |
| `VulkanSamplerManager` | 采样器管理 | VkSamplerKey |
| `VulkanPipelineManager` | 管线缓存 | VkPipelineKey / VkComputePipelineKey |
| `VulkanFrameBufferManager` | 帧缓冲管理 | FrameBuffer ID（含 layer/level 变体） |
| `VulkanRenderTargetManager` | 渲染目标管理 | 交换链 + 离屏目标 |
| `VulkanMaterialManager` | 材质描述符管理 | VkMaterialKey + setLayout |
| `VulkanMaterialDescriptors` | 材质级描述符集 | 材质哈希（池化） |
| `VulkanBufferObjectManager` | SSBO 管理 | `IdentityHashMap<BufferObject, VkBuffer>` |

### 15.2 资源工厂 (VkResourceFactory)

`VkResourceFactory` 是底层 Vulkan 资源的统一创建入口：

| 方法 | 说明 |
|------|------|
| `createBuffer(size, usage, properties)` | 创建 VkBuffer + VMA 分配（含持久映射指针） |
| `createImageView(image, format, aspect)` | 创建 VkImageView |
| `createDepth(w, h, depthFormat)` | 创建深度缓冲资源 |
| `createTexture2DFromBuffer(pixels, w, h, vkFormat)` | 从 CPU 数据创建纹理（Staging → GPU） |
| `createTextureFromSlices(slices, w, h, depth, ...)` | 2D 数组 / cube / 3D 逐层上传 |
| `uploadTextureData(tex, slices, w, h, ...)` | 原地重传（动态纹理，§15.7） |
| `modifyTexture(tex, data, w, h, x, y)` | 子区域更新（`Renderer.modifyTexture`） |
| `createEmptyTexture(w, h, depth, vkFormat, viewType)` | 空纹理（RTT/存储图像） |
| `createDepthTexture` / `createMultisampleColor` / `createMultisampleDepth` | 内部附件 |
| `create1x1Rgba8Texture(r, g, b, a)` | 1x1 纯色占位纹理 |
| `getAttachmentView(tex, mip, layer)` | cube face / array slice 的单层 2D 附件视图 |
| `copyBuffer(src, dst, size)` | 缓冲区拷贝 |
| `downloadImagePixels(...)` | GPU → CPU 像素回读 |
| `beginTransferBatch()` / `endTransferBatch()` | 批量传输优化 |

**批量传输机制**:
```
beginTransferBatch()
  ├─ 创建单次提交命令缓冲区
  ├─ 多次 createTexture2DFromBuffer() → 共享同一命令缓冲区
  └─ endTransferBatch() → 一次性提交 + 等待完成 + 清理 Staging 缓冲
```

### 15.3 VkBuffer 数据结构

```java
public final class VkBuffer {
    public long handle;          // VkBuffer 句柄
    public long memory;          // VMA Allocation 句柄
    public long capacity;        // 缓冲区容量（字节）
    public boolean isHostVisible; // 是否主机可见
    public long mappedPointer;   // VMA 持久映射指针（避免反复 map/unmap）
    public boolean isHostCoherent; // HOST_COHERENT：CPU 写入无需额外 flush
}
```

> 非 coherent 的 host-visible 内存在 `memCopy` 之后按脏区间调用
> `vmaFlushAllocation`（`VkResourceFactory.writeToMemory` 统一处理）。

### 15.4 网格资源 (VkMeshGpu)

```
jME3 Mesh
  └─ VertexBuffer[] (Position, Normal, TexCoord, Color, ...)
      │
      ├─ 每个 VertexBuffer → 独立 VkBuffer (VMA 分配)
      │   ├─ usage: VERTEX_BUFFER | TRANSFER_DST
      │   └─ memoryProperty: DEVICE_LOCAL (静态) 或 HOST_VISIBLE (动态)
      │
      └─ IndexBuffer (如有) → VkBuffer
          ├─ usage: INDEX_BUFFER | TRANSFER_DST
          └─ 支持 16位/32位索引
```

### 15.5 VulkanMeshManager 详细实现

`VulkanMeshManager` 管理 Mesh → VkMeshGpu 的映射，支持高效缓存和动态更新：

```
VulkanMeshManager
  ├─ cache: IdentityHashMap<Mesh, VkMeshGpu>   ← 基于对象身份的缓存
  ├─ reverseIndex: Map<VertexBuffer, Set<Mesh>> ← 反向索引（用于高效失效）
  ├─ rf: VkResourceFactory                      ← 资源工厂
  ├─ deferredReleaseQueue                        ← 延迟释放队列
  └─ currentFrameSlotSupplier                    ← 当前帧槽位提供者
```

**缓存策略**:
- 使用 `IdentityHashMap` 而非 `HashMap`，避免 `Mesh.equals()` 的开销
- 反向索引 `VertexBuffer → Set<Mesh>` 支持通过单个 VertexBuffer 快速定位并失效所有关联 Mesh

**动态/静态内存策略**:

| 缓冲类型 | 内存策略 | 说明 |
|----------|----------|------|
| 静态 (Static) | `DEVICE_LOCAL` + Staging 拷贝 | GPU 独占显存，通过 Staging Buffer 上传 |
| 动态 (Dynamic/Stream) | `HOST_VISIBLE` + 持久映射 | CPU 可直接写入，无需 Staging |
| 静态但被更新 | 首次更新升级为 `HOST_VISIBLE` 环形槽 | 避免每次更新都整网格重建 |

**动态缓冲环形槽（取代孤儿化）**:
```
updateBufferDataFast / reuploadReplacedVertexBuffers / refreshIndex
  ├─ 按 (mesh, attribute) 维护 VkBuffer[MAX_FRAMES_IN_FLIGHT + 1]
  ├─ 写入 ring[frameIndex % slots]（直接写持久映射指针）
  └─ gpu.vbos / gpu.ibo 指向当前槽；旧槽保持有效直到被复用
```
槽数比在飞帧数多 1，保证上一帧命令缓冲仍在引用的槽不会被提前覆写。稳态下每次更新只有
一次 `memCopy`，不再有 VMA 分配/释放；只有尺寸增长、属性删除或布局不兼容时才重建或
降级为整网格重建。`Static` usage 的 device-local 缓冲在第一次更新时会升级为 host-visible
环形槽——否则「每帧 `updateData`」会一直回落到 destroy + 重建（RTS 的 `MeshTrail` 曾因此
每帧发生约 120 次 VMA 创建，200 单位场景从 21.6 ms 降到 14.1 ms）。

**批量异步传输**:
```
getOrCreate(mesh)
  ├─ rf.beginTransferBatch()     ← 开始批量传输
  ├─ 为每个 VertexBuffer 创建 VBO
  ├─ 创建 IBO (如有)
  └─ rf.endTransferBatch()       ← 一次性提交所有传输命令
```

**每次绘制前的同步 (`refresh`)**:

jME 有两类“数据变了”的路径，后端必须都覆盖：

1. 同一个 `VertexBuffer` 对象被 `updateData(...)`：只设置 `isUpdateNeeded()`，
   由 `updateBufferDataFast` 写入当前帧的环形槽。
2. 整个 buffer 被换掉：`Mesh.clearBuffer(type)` + `Mesh.setBuffer(type, ...)`
   会创建一个**新的** `VertexBuffer`，旧 buffer 的 `updateNeeded` 与它无关，
   反向索引 `vbToMeshes` 也不认识它。`TerrainPatch` 的 LOD
   （`UpdatedTerrainPatch.updateAll()`）正是这条路。

`MeshBufferState` 负责第 2 类的纯 CPU 比较（属性/交错块身份、索引数据长度），其
`decideRefreshAction(mesh, gpu)` 给出四态决策。**属性不匹配优先于索引变更判定是有意顺序**
（继承 pre-C6 内联短路，见该方法 javadoc）：同帧既换属性又换索引时返回 REUPLOAD_VBOS，
由执行层在 reupload 成功后补 IBO。`VulkanMeshManager.refresh(mesh)` 在
`VKRenderer.renderMesh` 里每次 draw 前执行：

```
refresh(mesh)
  ├─ 第 1 步: 当前 VertexBuffer 带 isUpdateNeeded() → 写环形槽（无法就地更新时降级完整重建）
  └─ 第 2 步: decideRefreshAction 四态决策
        REUSE          → 无变化，直接复用原 VkMeshGpu
        REFRESH_INDEX  → 写 IBO 环形槽（indexCount / indexType 同步）
        REUPLOAD_VBOS  → 按属性写环形槽；索引若也在同帧被换，reupload 成功后补 IBO
        FULL_REBUILD   → 布局不兼容 / 交错块身份变化 → destroy + getOrCreate 重建
```

C6 起 `refresh` 返回仍有效的 `VkMeshGpu`（无缓存条目 / 第 1 步降级 / FULL_REBUILD
三种情形返回 null），`VKRenderer.renderMesh` 把它直送 `DrawCmdBuilder.build(...)`
的 6 参重载直接复用，省掉每 draw 第二次 MeshKey + HashMap 查找。

`VulkanMeshManager.indexUploadCount()` 是给 `VulkanTerrainTest` /
`VulkanUpdateBufferDataTest`（同帧双换证据链）用的诊断计数：
索引被换了但计数没动，demo 直接以非零退出码失败。

`[stats] meshUpload: vboCreate=…, vboDestroy=…, bytes=…, indexUploads=…, fullRebuild=…,
bufferWrites=…` 是上传路径的诊断计数：稳态下 `vboCreate` 不应随帧数增长，
`fullRebuild` 应为 0。

### 15.6 纹理资源 (VkTexture)

```
jME3 Texture
  └─ Image (像素数据)
      │
      ├─ VkImage (VMA 分配)
      │   ├─ format: 根据 Image.Format 映射
      │   ├─ usage: SAMPLED | TRANSFER_DST | TRANSFER_SRC | STORAGE | COLOR_ATTACHMENT(空渲染目标)
      │   └─ tiling: LINEAR 或 OPTIMAL
      │
      ├─ VkImageView
      │   └─ type: 2D / CUBE / 2D_ARRAY / 3D
      │
      ├─ attachmentViews: Map<(mip, layer), VkImageView>
      │   └─ cube face / array slice 的单层 2D 附件视图，随纹理销毁
      │
      └─ Staging Buffer (CPU → GPU 传输)
          ├─ usage: TRANSFER_SRC
          └─ memoryProperty: HOST_VISIBLE | HOST_COHERENT
```

**空的渲染目标纹理**：`Image.getData(0) == null` 的纹理（`new Texture2D/TextureCubeMap/
TextureArray(...)` 后直接挂到 `FrameBuffer`）会创建真实 VkImage，而不是回退到白纹理。
`TextureCubeMap` 强制 6 层并带 `VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT`；
`VkTextureFactory.getAttachmentView(tex, mip, layer)` 会为 cube face/array slice
创建（并缓存）单层 `2D` 视图 —— 整张 `CUBE`/`2D_ARRAY` 视图不能作为颜色附件。

### 15.7 VulkanTextureManager 详细实现

`VulkanTextureManager` 管理 Texture → VkTexture 的映射，支持格式转换和 sRGB 控制：

```
VulkanTextureManager
  ├─ cache: WeakHashMap<Texture, VkTexture>   ← 弱引用缓存（允许 GC 回收）
  ├─ whiteTex: VkTexture                      ← 白色占位纹理
  ├─ rf: VkResourceFactory
  ├─ deferredReleaseQueue
  ├─ currentFrameSlotSupplier
  └─ linearizeSrgbSupplier: BooleanSupplier   ← sRGB 线性化开关
```

**格式转换**（统一走 `VkFormats`，见 §33.3）：

| jME3 格式 | 转换操作 | Vulkan 格式 |
|-----------|----------|-------------|
| `RGBA8` | 直接使用 | `R8G8B8A8_UNORM`（sRGB 时 `_SRGB`） |
| `ABGR8` / `ARGB8` / `BGR8` / `RGB8` | 通道重排/补齐为 RGBA8 | `R8G8B8A8_UNORM` |
| `BGRA8` | 直接使用 | `B8G8R8A8_UNORM` |
| `Luminance8` | 单通道 | `R8_UNORM` |
| `Luminance8Alpha8` | 双通道 | `R8G8_UNORM` |
| `RGBA16F` | 直接使用 | `R16G16B16A16_SFLOAT` |
| `RGBA32F` | 直接使用 | `R32G32B32A32_SFLOAT` |
| `Depth24` | 有模板位 | `D24_UNORM_S8_UINT` |
| `Depth32F` | 无模板 | `D32_SFLOAT` |

**sRGB 检测**:
- 当 `linearizeSrgbImages = true` 时，RGB8/RGBA8 纹理使用 `_SRGB` 格式变体
- 通过 `VulkanRuntime.setLinearizeSrgbImages()` 运行时动态切换
- 切换时自动销毁所有已缓存纹理，强制按新格式重新上传

**失效机制**:
- `invalidate(Texture)` → 从缓存移除，注册到延迟释放队列
- `invalidateByImage(Image)` → 通过 Image 对象反向查找并失效关联纹理

**动态更新（jME 的 `Image.setUpdateNeeded()` / `Texture.setImage(...)`）**:

`getOrCreate` 命中缓存后不再直接返回，而是先做一次刷新判定
（`VkTexture.sourceImage` 记录建纹理时用的 `Image` 实例）：

| 情况 | 处理 |
|------|------|
| 同一个 `Image`，尺寸/VkFormat/视图类型不变，`isUpdateNeeded()` | 原地重传：`VkResourceFactory.uploadTextureData` 用 staging buffer 覆写已有的 VkImage（`*_OPTIMAL → TRANSFER_DST → SHADER_READ_ONLY`），**不**重建 view/sampler，描述符集与 `VkMaterialKey` 继续命中 |
| `Texture.setImage(newImage)`（`sourceImage != img`）或尺寸/格式/mip 链变化 | 旧纹理进延迟释放队列，按新 Image 走正常创建流程 |
| `Image.getData(0) == null`（RTT/离屏目标） | 不重传，避免把 GPU 渲染结果覆盖成空 |

上传成功后调用 `Image.clearUpdateNeeded()`，与 GL 后端 `updateTexImageData` 的语义一致。
动态字体（`ttfdecoder` 按需烘焙字形页）和动画贴图都依赖这条路径；
`VulkanDynamicTextureTest`（`gpuSmoke`）逐帧改像素、每 8 帧换 Image，并回读离屏中心像素做断言。

### 15.8 VulkanBufferObjectManager (SSBO 管理)

`VulkanBufferObjectManager` 管理 jME3 `BufferObject` → `VkBuffer` 的映射，用于计算着色器和 SSBO：

```
VulkanBufferObjectManager
  ├─ cache: IdentityHashMap<BufferObject, VkBuffer>
  ├─ rf: VkResourceFactory
  ├─ deferredReleaseQueue
  └─ currentFrameSlotSupplier
```

**内存策略**:
- 使用 `HOST_VISIBLE | HOST_COHERENT` 内存，支持零延迟 CPU 写入
- 通过 VMA 持久映射指针 (`mappedPointer`) 直接写入，无需反复 map/unmap
- 当数据超过当前缓冲区容量时自动增长（创建新缓冲区，旧缓冲区延迟释放）

**数据更新**:
```
updateData(bo)
  ├─ 获取或创建 VkBuffer
  ├─ 如果 mappedPointer != 0 → memCopy 直接写入
  └─ 否则 → rf.writeToMemory() 通过 VMA 写入
```

### 15.9 VMA 内存分配

所有 GPU 资源通过 VMA (Vulkan Memory Allocator) 分配：
- 自动管理内存块池化
- 智能选择 DEVICE_LOCAL / HOST_VISIBLE 内存类型
- 避免显存碎片化

**VMA 分配策略**:

| 资源类型 | VMA Usage | 内存属性 |
|----------|-----------|----------|
| 静态 VBO/IBO | `AUTO_PREFER_DEVICE` | `DEVICE_LOCAL` |
| 动态 VBO | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` |
| UBO | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` (持久映射) |
| SSBO | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` |
| 纹理 (GPU) | `AUTO_PREFER_DEVICE` | `DEVICE_LOCAL` |
| Staging Buffer | `AUTO_PREFER_HOST` | `HOST_VISIBLE \| HOST_COHERENT` |
| 深度缓冲 | `AUTO_PREFER_DEVICE` | `DEVICE_LOCAL` |

---

## 16. 材质系统

### 16.1 架构概览

材质系统将 jME3 的 `Material` 对象映射为 Vulkan 描述符集：

```
VulkanMaterialManager
  ├─ 材质哈希 → VulkanMaterialDescriptors 查询
  ├─ 纹理解析 (jME3 Texture → VkTexture)
  ├─ 采样器创建 (Texture → VkSampler)
  └─ 描述符集写入与缓存

VulkanMaterialDescriptors
  ├─ DescriptorPool (材质专用池)
  ├─ DescriptorSetLayout
  ├─ 缓存: VkMaterialKey → DescriptorSet
  └─ 自动增长策略
```

### 16.2 VkMaterialKey

材质配置的唯一标识，包含纹理解析结果：

```java
public final class VkMaterialKey {
    public final long tex0View;       // 主颜色贴图 ImageView
    public final long tex0Sampler;    // 主颜色贴图采样器
    public final long lightView;      // 光照贴图 ImageView
    public final long lightSampler;   // 光照贴图采样器
}
```

### 16.3 材质布局键 (MaterialLayoutKey)

`VulkanMaterialManager` 使用 `MaterialLayoutKey` 作为缓存键，组合了材质配置和 Set 布局：

```
MaterialLayoutKey = VkMaterialKey + setLayout handle
```

### 16.4 VulkanMaterialDescriptors 池配置

材质描述符池的初始配置：

| 参数 | 值 | 说明 |
|------|-----|------|
| `initialMaxSets` | 4096 | 初始最大 Set 数量 |
| `uniformBufferDynamic` | maxSets | 动态 UBO 描述符 |
| `combinedImageSampler` | maxSets * 2 | 纹理采样器描述符 |
| 增长策略 | 翻倍 | 池满时容量翻倍 |

### 16.5 材质缓存统计

通过 `VulkanRuntimeStats` 追踪材质缓存效率：

| 计数器 | 说明 |
|--------|------|
| `materialHit` / `materialMiss` | 全局材质缓存命中/未命中 |
| `materialSetAlloc` / `materialSetWrite` | 描述符集分配/写入次数 |
| `materialPoolGrow` | 材质描述符池增长次数 |
| `frameMaterialHit` / `frameMaterialMiss` | 帧级缓存命中/未命中 |
| `frameMaterialSetWrite` | 帧级描述符集写入次数 |

---

## 17. 采样器管理

### 17.1 VulkanSamplerManager

`VulkanSamplerManager` 基于 `VkSamplerKey` 对 VkSampler 进行去重缓存：

```
Texture (jME3)
  └─ 提取采样参数 → VkSamplerKey
      ├─ magFilter / minFilter
      ├─ wrapS / wrapT / wrapR
      ├─ anisotropicFilter
      └─ lodBias
          │
          ├─ 查缓存 → 命中则返回已有 VkSampler
          └─ 未命中 → vkCreateSampler → 存入缓存
```

### 17.2 VkSamplerKey

采样器配置的唯一标识 (`VkSamplerKey.java`)，基于 jME3 `Texture` 对象的采样参数构建：

| 字段 | 类型 | 来源 |
|------|------|------|
| `magFilter` | `int` | `Texture.MagFilter.ordinal()` — 放大过滤器 |
| `minFilter` | `int` | `Texture.MinFilter.ordinal()` — 缩小过滤器 |
| `wrapS` | `int` | `Texture.WrapMode.ordinal()` — S 轴环绕模式 |
| `wrapT` | `int` | `Texture.WrapMode.ordinal()` — T 轴环绕模式 |
| `aniso` | `int` | `Texture.getAnisotropicFilter()` 或全局 `defaultAniso` (取最大值) |

### 17.3 各向异性过滤

运行时可通过 `VulkanRuntime.setDefaultAnisotropicFilter(level)` 动态调整默认各向异性过滤级别：
- 最小值为 1（无各向异性）
- 最大值为设备限制 (`maxSamplerAnisotropy`)

---

## 18. 绘制命令队列与排序

### 18.1 DrawQueue

`DrawQueue` 先按**提交顺序**收集每帧命令，再在录制前按渲染目标切分为 `RenderPass`：

```
DrawQueue
  ├─ draws: ArrayList<DrawCmd>          ← 提交顺序（含空/不可渲染命令，排序时跳过）
  ├─ computeList: ArrayList<ComputeCmd>(128)
  ├─ copyList: ArrayList<CopyCmd>(32)
  └─ passes: ArrayList<RenderPass>      ← precomputeAndSort() 派生

RenderPass（池化，C7）
  ├─ target: FrameBuffer 或 null（主帧缓冲）
  ├─ width/height, colorLayer/colorLevel, depthLayer/depthLevel
  ├─ clearColor/clearDepth/clearStencil + backgroundColor
  ├─ opaque: ArrayList<DrawCmd>         ← 按 sortKey 升序
  └─ transparent: ArrayList<DrawCmd>    ← 保持提交顺序
```

**Pass 切分规则**：`(frameBuffer, colorLayer, colorLevel, depthLayer, depthLevel)`
任一变化即开始新的 `RenderPass`。同一 `FrameBuffer` 的不同 cube face / array slice
会得到不同 pass（§21、§35.4）。

**不透明判定**: `depthTest && depthWrite && blendMode == Off` 进入 `opaque`，否则进入
`transparent`（不会跨 pass 排序）。

**容量限制**: `MAX_QUEUED_DRAWS = 200,000`（`draws + computeList` 合计），
`MAX_QUEUED_COPIES = 64`。超限时只丢弃并累计 `[stats] dropped:` 计数，控制流不变。

### 18.2 排序策略

`DrawQueue.precomputeAndSort()` 为每个 DrawCmd 计算 `sortKey`（若尚未计算）并排序：

```
sortKey = (pipelineHash << 32) | materialHash
```

排序规则：
- 不透明物体: 每个 pass 内按 `sortKey` 升序排列（管线哈希为主键，材质哈希为次键）
- 透明物体: 每个 pass 内保持原始提交顺序（画家算法）
- 目的: 先按管线分组，再按材质分组，减少管线切换和描述符集切换

`MaterialBatchKey` 在排序阶段按需计算（`computeBatchKey`），因此它不含
`sortKey` 之外的新语义；`AutoInstanceMergeRule` 直接复用这个键做合并判定（§37）。

### 18.3 DrawCmd 数据模型

`DrawCmd` 是从对象池 (`POOL[65536]`) 获取的可回收对象，封装单次绘制所需的全部状态：

```
DrawCmd (对象池复用, lock-free)
  ├─ 视口/裁剪
  │   ├─ vpX, vpY, vpW, vpH: int               ← 视口像素矩形
  │   ├─ clipEnabled: boolean                   ← 是否启用裁剪
  │   ├─ clipX, clipY, clipW, clipH: int        ← 裁剪矩形
  │   └─ depthRangeStart, depthRangeEnd: float  ← 深度范围
  │
  ├─ 渲染目标
  │   ├─ frameBuffer: FrameBuffer               ← null = 主帧缓冲
  │   ├─ frameBufferLayer / frameBufferLevel    ← 颜色附件 cube face / mip
  │   ├─ frameBufferDepthLayer/DepthLevel       ← 深度附件 layer/mip
  │   ├─ clearColor / clearDepth / clearStencil
  │   └─ backgroundColor: ColorRGBA
  │
  ├─ 几何体
  │   ├─ mesh: Mesh / lod / count
  │   └─ instanceData: VertexBuffer[]
  │
  ├─ 着色器（五阶段）
  │   ├─ vertSrc / tescSrc / teseSrc / geomSrc / fragSrc
  │   ├─ vertDefines / fragDefines（合并后的 defines 文本）
  │   ├─ finalVertSrc / finalTescSrc / finalTeseSrc / finalGeomSrc / finalFragSrc
  │   ├─ vertHash / fragHash
  │   └─ shaderStages: ShaderStageSet         ← isRenderable() 要求 VS+FS
  │
  ├─ 纹理快照
  │   ├─ jmeTex0Snapshot / jmeLightSnapshot / jmeExtraSnapshot
  │   ├─ tex0SamplerSnapshot / lightSamplerSnapshot / extraSamplerSnapshot: long
  │   ├─ customImageSlots[32] / customImageTextures[32] / customImageCount
  │   └─ useWhiteTex0 / useWhiteLight / useWhiteExtra
  │
  ├─ 管线状态
  │   ├─ renderState: RenderState
  │   ├─ variant: VkVariantKey
  │   ├─ pipelineKey: VkPipelineKey / pipeline: VulkanPipeline
  │   ├─ uboLayout: VkUboLayout / bindingPlan: PipelineDescriptorBindingPlan
  │   ├─ pushConstantSize / pcFloats
  │   └─ materialBatchKey: MaterialBatchKey
  │
  ├─ Uniform 数据
  │   ├─ wvpSnapshot: Matrix4f / colorSnapshot: ColorRGBA
  │   ├─ uboData: float[1024]（按需扩容）
  │   ├─ uboUsedFloats / uboIsStatic / timeFromJme
  │   └─ uboDynamicOffset: int（executor 填入）
  │
  ├─ 资源绑定
  │   ├─ ssbos: BufferObject[16]
  │   ├─ images: TextureImage[16]
  │   └─ materialKeySnapshot / materialResolvePlan
  │
  └─ 排序/提交
      ├─ sortKey: long
      ├─ submissionIndex: int
      ├─ objectId: int
      ├─ profileTaskId: int（-1 = 不参与计时）
      └─ profileBegin / profileEnd: boolean
```

**对象池参数**:
| 池 | 容量 |
|----|------|
| `DrawCmd.POOL` | 65536 |
| `ComputeCmd.POOL` | 256 |
| `CopyCmd.POOL` | 64 |

### 18.4 ComputeCmd 数据模型

`ComputeCmd` 封装计算着色器调度所需的状态，同样使用对象池：

```
ComputeCmd (对象池复用)
  ├─ groupX, groupY, groupZ: int              ← 工作组数量
  ├─ shader: Shader                            ← jME3 着色器引用
  ├─ compSrc, compDefines, finalCompSrc: String ← 计算着色器源码
  ├─ compHash: int                             ← 源码哈希
  ├─ pipelineKey: VkComputePipelineKey         ← 计算管线缓存键
  ├─ uboData: float[256]                       ← Per-Dispatch UBO 数据 (1KB)
  ├─ uboDynamicOffset: int                     ← 动态 UBO 偏移量
  ├─ ssbos: BufferObject[16]                   ← SSBO 绑定
  └─ images: TextureImage[16]                  ← Storage Image 绑定
```

### 18.5 CopyCmd 数据模型

`CopyCmd` 封装帧缓冲拷贝操作：

```
CopyCmd (对象池复用)
  ├─ src: FrameBuffer                          ← 源帧缓冲
  ├─ dst: FrameBuffer                          ← 目标帧缓冲
  ├─ copyColor: boolean                        ← 是否拷贝颜色
  └─ copyDepth: boolean                        ← 是否拷贝深度
```

---

## 19. 前端状态追踪器

### 19.1 FrontendStateTracker

`FrontendStateTracker` 追踪 jME3 引擎前端设置的所有渲染状态，替代 OpenGL 的全局状态机：

```
FrontendStateTracker
  ├─ background: ColorRGBA              ← 清屏颜色
  ├─ clearColor/clearDepth/clearStencil ← 清除标志
  ├─ viewport: (x, y, w, h)            ← 视口
  ├─ clipRect: (x, y, w, h)            ← 裁剪矩形
  ├─ currentShader: Shader              ← 当前着色器
  ├─ currentFb: FrameBuffer             ← 当前帧缓冲
  ├─ mainFrameBufferOverride: FrameBuffer ← 主帧缓冲替换（离屏 RTT）
  ├─ fbColorLayer/Level, fbDepthLayer/Level ← 当前附件的 cube face / mip
  ├─ currentTextures: Texture[16]       ← 纹理绑定数组
  ├─ currentSsbos: BufferObject[16]     ← SSBO 绑定数组
  ├─ currentUbos: BufferObject[16]      ← 应用 UBO 绑定数组
  ├─ currentImages: TextureImage[16]    ← 存储图像绑定数组
  ├─ renderState: RenderState           ← 渲染状态
  ├─ material: Material                 ← 当前材质
  ├─ wvpMatrix: Matrix4f               ← 世界-视图-投影矩阵
  ├─ color: ColorRGBA                   ← 当前颜色
  ├─ depthRange: (start, end)           ← 深度范围
  ├─ alphaToCoverage: boolean           ← A2C 开关
  └─ stateVersion / lastSnapshotVersion ← 未变化时复用上次快照与纹理指纹
```

**纹理槽位语义常量**:

| 常量 | 值 | 说明 |
|------|-----|------|
| `UNIT_TEX0` | 0 | 主颜色贴图 |
| `UNIT_LIGHT` | 1 | 光照贴图/阴影贴图 |
| `UNIT_EXTRA` | 2 | 额外纹理（如法线贴图） |

### 19.2 状态快照

每次 `renderMesh()` 调用时，`FrontendStateTracker` 生成一个不可变的 `RendererStateSnapshot`：

```java
RendererStateSnapshot snap = stateTracker.createSnapshot();
DrawCmd dc = drawCmdBuilder.build(mesh, lod, count, instanceData, snap);
```

快照包含构建 DrawCmd 所需的所有状态信息，确保命令的自包含性。

---

## 20. 输入系统 (SDL3)

### 20.1 架构

SDL3 输入设备由 **jme3-lwjgl3** 提供（`com.jme3.input.lwjgl`），本模块只负责在
`VulkanContext` 中实例化并把 SDL 事件转发给它们：

```
VulkanContext
  ├─ SdlKeyInput        ← 键盘输入（jme3-lwjgl3）
  ├─ SdlMouseInput      ← 鼠标输入（jme3-lwjgl3）
  └─ SdlJoystickInput   ← 手柄/摇杆输入（jme3-lwjgl3）
```

本仓库源码中**没有** `SdlKeyMap` / `SdlGameControllerDb` 等类；手柄数据库由
jme3-lwjgl3 的 SDL 实现自行加载。

### 20.2 事件处理流程

```
VulkanContext.runLoop()
  └─ pollSdlEvents(dispatchToInputs)
      ├─ SDL_PollEvent() 循环
      │   ├─ SDL_EVENT_QUIT → listener.requestClose(false)
      │   ├─ SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED / RESIZED / DISPLAY_CHANGED
      │   │   → updateSizes() → runtime.requestResize()
      │   └─ dispatchSdlEvent(event) → SdlKeyInput/SdlMouseInput/SdlJoystickInput
      └─ ...
```

### 20.3 键盘映射

`SdlKeyInput`（jme3-lwjgl3）负责 SDL scancode → jME3 `KeyInput` 常量映射，
并处理 `SDL_EVENT_TEXT_INPUT`。本模块只确保事件携带正确的窗口 ID。

### 20.4 鼠标输入 (SdlMouseInput)

`SdlMouseInput` 提供完整的鼠标输入支持：

| 功能 | 说明 |
|------|------|
| 移动 | `SDL_EVENT_MOUSE_MOTION` → 相对/绝对坐标 |
| 按键 | `SDL_EVENT_MOUSE_BUTTON_DOWN/UP` |
| 滚轮 | `SDL_EVENT_MOUSE_WHEEL` |
| 光标可见性 | `SDL_ShowCursor()` |
| X11 Warp Grab | X11 平台下的鼠标捕获模式 |

### 20.5 手柄输入 (SdlJoystickInput)

`SdlJoystickInput` 提供游戏手柄支持：

| 功能 | 说明 |
|------|------|
| 热插拔 | `SDL_EVENT_GAMEPAD_ADDED/REMOVED` |
| 轴输入 | `SDL_EVENT_GAMEPAD_AXIS` (摇杆/扳机) |
| 按键 | `SDL_EVENT_GAMEPAD_BUTTON_DOWN/UP` |
| 震动 | `SDL_RumbleGamepad()` |
| 虚拟手柄 | 支持虚拟手柄设备 |

### 20.6 窗口 ID

`VulkanContext.getWindowId()` 返回 SDL 窗口 ID，供输入类校验事件归属。

### 20.7 VulkanContext 详细实现

`VulkanContext` 继承 `LwjglWindow` 并实现 `JmeContext` + `WindowHost`：

```
VulkanContext
  ├─ createContext(settings)
  │   ├─ configureSdlVulkanLoader()      ← macOS 桥接，§28.3
  │   ├─ SDL_InitSubSystem(VIDEO | EVENTS)
  │   ├─ SDL_CreateWindow(VULKAN | HIDDEN | RESIZABLE | HIGH_PIXEL_DENSITY)
  │   ├─ 位置/全屏/DPI → applyFullscreenMode() + updateSizesInternal()
  │   ├─ 创建 SdlKeyInput / SdlMouseInput / SdlJoystickInput
  │   ├─ new VulkanRuntime(settings) + new VKRenderer(...)（或 rebind）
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
  │   ├─ 复用同一个 VKRenderer（只 rebind 新 runtime）
  │   ├─ destroyContext() + createContext() + initContextFirstTime()
  │   └─ 失败时退避 300 ms 重试一次，仍失败才关闭应用
  │
  └─ destroyContext()
      ├─ runtime.cleanup()
      └─ SDL_DestroyWindow()
```

**窗口创建失败的诊断**：`describeWindowCreationFailure()` 会在异常中附带 SDL 视频驱动、
可用驱动列表与 `SDL_HINT_VULKAN_LIBRARY`；当驱动是 `offscreen`/`dummy` 时提示
“没有可用的桌面会话 / `SDL_VIDEO_DRIVER` 被设置”（§34.1）。

> 早期文档提到的“通过反射设置父类 window 字段”和
> `SDL_SetHint(SDL_HINT_RENDER_DRIVER, "software")` 已不存在。

### 20.8 VulkanSystemDelegate

`VulkanSystemDelegate`（`com.jme3.renderer.vulkan`）是 jME3 的系统委托实现：

| 方法 | 说明 |
|------|------|
| `newContext(settings, type)` | Vulkan 被选中时创建 `VulkanContext`；**只支持 `Display`**，其他类型抛 `UnsupportedOperationException` |
| `getPlatformAssetConfigURL()` | 返回 `/com/jme3/asset/Vulkan.cfg`，缺失时回退父类 |
| `RENDERER_NAME` | 常量 `"icyboxs.Vulkan"`，可写入 `settings.setRenderer(...)` |

选择逻辑：`-Djme3.renderer=vulkan`（或 `JME3_RENDERER=vulkan`）**或**
`settings.getRenderer()` 等于 `RENDERER_NAME`。

### 20.9 音频

本模块**不提供** `NullAudioRenderer` 之类的音频实现：`VulkanSystemDelegate` 继承
`JmeDesktopSystem`，音频仍由 jME3 桌面系统的默认实现负责。若应用不需要音频，应在
`AppSettings` / 平台插件层面关闭，而不是依赖本后端。

---

## 21. 帧缓冲与离屏渲染

### 21.1 帧缓冲管理

`VulkanFrameBufferManager` 管理 jME3 `FrameBuffer` 对象到 Vulkan 资源的映射：

```
jME3 FrameBuffer
  ├─ ColorBuffer (RenderBuffer)
  │   └─ VkTexture (Image + ImageView)
  ├─ DepthBuffer (RenderBuffer)
  │   └─ VkTexture (Image + ImageView)
  └─ samples: int (多重采样数)
```

### 21.2 VulkanRenderTargetManager

`VulkanRenderTargetManager` 统一管理交换链和离屏渲染目标：

```
VulkanRenderTargetManager
  ├─ swapchain: VulkanSwapchain         ← 主交换链
  ├─ offscreen: VkOffscreenTarget       ← 离屏渲染目标
  ├─ offscreenJmeTex: Texture2D         ← 离屏目标的 jME3 纹理封装
  ├─ rf: VkResourceFactory
  ├─ vsync: boolean
  │
  ├─ init(w, h, srgb)                   ← 初始化交换链 + 离屏目标
  ├─ recreate(w, h, srgb)               ← 重建（窗口尺寸变化时）
  ├─ isOffscreenCarrier(tex)            ← 判断纹理是否为离屏载体
  ├─ getOffscreenColorOrWhite(whiteTex) ← 获取离屏颜色纹理或白色占位
  └─ cleanup()                          ← 销毁所有资源
```

### 21.3 离屏渲染目标

`VkOffscreenTarget` 封装离屏渲染目标：

```
VkOffscreenTarget
  ├─ color: VkTexture           ← 离屏颜色纹理
  ├─ depth: VkDepthResources    ← 离屏深度缓冲
  ├─ width / height: int        ← 尺寸
  ├─ colorLayout: int           ← 颜色纹理当前布局
  └─ depthLayout: int           ← 深度缓冲当前布局
```

- 提供离屏颜色纹理 (`offscreenJmeTex`)
- 供后处理效果使用
- 尺寸跟随主帧缓冲，窗口变化时随交换链一起重建

### 21.4 FrameBuffer 拷贝

`VKRenderer.copyFrameBuffer()` 生成 `CopyCmd`，在 RenderPass 外执行：
- 支持颜色/深度分别拷贝
- 自动处理多重采样解析 (`vkCmdResolveImage`)
- 非 MSAA 情况使用 `vkCmdBlitImage`

### 21.5 FrameBuffer 读取

`VKRenderer.readFrameBufferWithFormat()` 委托 Runtime 读取像素数据：
- 默认格式: RGBA8
- 通过 Staging Buffer 从 GPU 传回 CPU
- 支持格式: RGB8, RGBA8, BGR8, ABGR8, Luminance8, Luminance8Alpha8
- BGRA→RGBA 通道自动转换
- 垂直翻转（Vulkan 坐标系 Y 轴向下，jME3 向上）
- 按 `RenderBuffer.getLevel()/getFace()/getLayer()` 读取指定 mip / cube face /
  array slice（cube face 在 Vulkan 里就是 array layer 0..5）

**读取前的离屏同步**：本后端把绘制推迟到 swapchain 帧末，而 jME 的
`readFrameBuffer` 是同步语义。`readFrameBufferWithFormat` 会先调用
`VulkanRuntime.flushOffscreenDraws(this)`：

```
待录制队列全是离屏目标？
  ├─ 是 → vkDeviceWaitIdle
  │        → DefaultFrameRecorder.recordOffscreenPasses()（只录制 target != null 的 pass + 离屏 copy）
  │        → vkQueueSubmit + 等待 fence
  │        → 回收这批 DrawCmd（主目标 draw 保持排队）
  └─ 否 → 跳过（避免在缺少 swapchain 图像时破坏绘制顺序；主帧缓冲回读仍读最近已提交帧）
```

没有这一步时，`EnvironmentCamera`/`LightProbeFactory`（在 AppState 的 `render()` 里
先渲染 6 个离屏 viewport、立刻 `readFrameBuffer`）会读到上一帧甚至未初始化的内容。
`VulkanOffscreenReadbackTest` 每帧切换离屏颜色并在回读后断言，就是用来锁定这个顺序的。

### 21.6 颜色附件格式校验

`VulkanRuntimeFacade.getPassKey()` 在生成新的 `PassKey` 时，会用
`vkGetPhysicalDeviceFormatProperties`（按格式缓存，见 `VkContext`）逐个校验颜色/深度
附件是否真的支持 `VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT` /
`VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT`。

- **BC/ETC/BC7 等块压缩格式只能采样，不能作为渲染目标**。Vulkan 核心规范本来如此，
  Metal 更严格：`MTLPixelFormatBC3_RGBA_sRGB` 作为 color render target 会直接触发
  `Render Pipeline Descriptor Validation` 断言，把进程带走。现在改为抛出
  `IllegalArgumentException`，消息里带 FBO 尺寸/采样数、附件索引、jME `Image.Format`、
  Vulkan 格式名、纹理名/`AssetKey`、是否为空的渲染目标、以及当前着色器名。
- 只在校验缓存 miss 时执行，正常帧零开销；`DefaultFrameRecorder` 在创建内部附件
  （MSAA / 无 `Texture` 的 `RenderBuffer`）前还有一层兜底断言。
- `-Djme3.vulkan.passFormatCheck=warn` 改为每个 FrameBuffer 只 warning 一次，
  `off` 关闭校验；`-Djme3.vulkan.debug.formats=true` 会为每个新 `PassKey` 打印
  `colorFormats/depthFormat/samples`，用于一次性列出场景里的全部离屏目标格式。

> 正确做法：`FrameBuffer` 的颜色附件用未压缩格式（`RGBA8` / `RGBA16F` / `RGBA32F`），
> DDS/BC 纹理只用于采样。Vulkan 没有可写的块压缩渲染目标。

---

## 22. 全屏通道 (Fullscreen Pass)

### 22.1 没有专用类，复用常规绘制流程

后端**不再**提供专用的全屏通道类。离屏结果回到屏幕的所有路径都走普通绘制：

- **后处理**：jME 的 `FilterPostProcessor` 把 `Filter` 渲染到一个全屏 `Quad`，
  由 `RenderManager` 正常提交 → `DrawCmd` → `DefaultFrameRecorder` 录制。
  滤镜的输入纹理就是普通 `Texture2D`，走 `set = 1, binding = N` 的采样器路径。
- **多 pass / MRT**：`PassKey` 携带每个附件的颜色/深度格式与采样数，
  `DefaultFrameRecorder` 在每次 `setFrameBuffer` 时开始/结束一次
  `vkCmdBeginRenderingKHR`（见 §21）。
- **呈现**：交换链图像本身就是默认 pass 的颜色附件，格式由 `VkContext` 选定，
  与 `PassKey` 保持一致（见 §24）。

### 22.2 为什么不保留专用通道

旧版本有 `VulkanFullscreenPass`（自建管线 + 全屏三角形 + 自带描述符池），在
3.10.0-beta3.0 的重构中删除，原因是：

| 旧实现的代价 | 现方案 |
|---|---|
| 自带 `VkPipelineLayout`/描述符池，绕开 `VkPipelineKey`，无法与 MSAA/MRT/模板组合 | 走 `VkPipelineKey`，天然支持这些组合 |
| 需要单独维护"离屏纹理→屏幕"的格式与 sRGB 处理 | 与普通 pass 共用 `PassKey`/`VkFormats` |
| 又多一套管线创建/销毁路径 | 只有 `VulkanPipelineManager` 一条路径 |

验证方式：`VulkanFilterTest`（`FilterPostProcessor` + Bloom 等滤镜）与
`VulkanRttTest` 都在 `gpuSmoke` 清单里，校验层零报错。

---

## 23. 计算着色器支持

### 23.1 调用链

```
VKRenderer.dispatchCompute(numGroupsX, numGroupsY, numGroupsZ)
  ├─ stateTracker.createSnapshot()
  ├─ drawCmdBuilder.buildCompute(groupsX, groupsY, groupsZ, snap)
  │   ├─ 提取计算着色器源码 (ShaderSourceExtractor)
  │   ├─ 计算着色器源码哈希 → VkComputePipelineKey
  │   ├─ 打包 SSBO/Image/UBO 引用到 ComputeCmd
  │   └─ 对象池获取 ComputeCmd
  └─ drawQueue.enqueueCompute(ComputeCmd)

DefaultFrameRecorder.recordFrame():
  ├─ [在 BeginRendering 之前]
  └─ drawExecutor.executeComputeList(cmd, stack, frameIndex, frame, computes)
      ├─ 获取 ComputePipeline (通过 VkComputePipelineKey 查缓存)
      ├─ 布局转换: 存储图像 → VK_IMAGE_LAYOUT_GENERAL
      ├─ 绑定 ComputePipeline (vkCmdBindPipeline)
      ├─ 绑定 DescriptorSets (via DescriptorSetBinder)
      ├─ Push Constants (若有)
      ├─ vkCmdDispatch(cmd, x, y, z)
      └─ 布局转换: 存储图像 → VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
```

### 23.2 VkComputePipelineKey

计算管线的唯一标识，基于计算着色器源码哈希（单个计算阶段，无顶点/片元）：

```
VkComputePipelineKey
  ├─ compHash: int     ← 计算着色器源码哈希
  └─ 用于 Map<VkComputePipelineKey, VulkanPipeline>
```

### 23.3 计算管线创建

计算管线通过 `VulkanPipeline` 的第二个构造函数（单编译阶段）创建：
```
VkComputePipelineCreateInfo
  ├─ stage: VK_SHADER_STAGE_COMPUTE_BIT (ShaderModule + "main")
  ├─ layout: VkPipelineLayout (含 DescriptorSetLayouts + PushConstants)
  └─ vkCreateComputePipelines()
```

### 23.4 计算着色器反射

`VkReflectionManager.reflectCompute(ShaderArtifact comp)` 使用独立的反射键 `VkReflectionCacheKey(0, 0, compHash)`：
- 提取 STORAGE_BUFFER / STORAGE_IMAGE / UNIFORM_BUFFER 绑定
- 提取 PUSH_CONSTANT 大小
- 通过 `SpirvReflector.reflectCompute()` 调用 SPIRV-Cross

### 23.5 SSBO/存储图像绑定

计算命令通过 `ComputeCmd.ssbos[]` 和 `ComputeCmd.images[]` 携带 SSBO 和存储图像引用：
- `PlanDrivenSetResolver.writeStorageBufferBinding()` 从 computeCmd 读取 SSBO 并写入描述符
- `PlanDrivenSetResolver.writeStorageImageBinding()` 从 computeCmd 读取存储图像并写入描述符

### 23.6 VulkanComputeTest 测试

`VulkanComputeTest` 验证计算着色器的完整流程：着色器编译 → 管线创建 → 描述符绑定 → Dispatch → 结果回读。

---

## 24. sRGB 与 Gamma 校正

### 24.1 双格式支持

`VkContext` 同时维护两种颜色格式：
- `colorFormatUnorm`: 线性空间 (B8G8R8A8_UNORM)
- `colorFormatSrgb`: sRGB 空间 (B8G8R8A8_SRGB)

### 24.2 控制开关

| 参数 | 说明 |
|------|------|
| `mainFbSrgb` | 主帧缓冲是否使用 sRGB 格式（写屏时是否做 linear→sRGB 编码） |
| `linearizeSrgbImages` | 是否对加载的纹理进行 sRGB 线性化（`_SRGB` 贴图格式，采样时解码） |

### 24.2b 编码发生在哪里（与 GL 后端的差异）

jME 的 GL/ANGLE 后端在 LWJGL3 下把主帧缓冲设成**线性**（`setMainFrameBufferSrgb(false)`），
再把场景渲染到离屏 FBO，最后由 `LwjglWindow` 用 `Blit.j3md`（`linearToSrgb()`）拷贝到窗口。
也就是说 GL 的最后一次编码发生在**一条全屏 blit 着色器**里。

本后端没有那条 blit 路径，因此直接让主帧缓冲本身是 sRGB：
swapchain、`defaultPassKey`、主窗口 MSAA 颜色附件都使用 `_SRGB` 格式，
由硬件在写入时完成 linear→sRGB 编码（零额外开销，曲线与 GL 的 `linearToSrgb` 一致）。

如果漏掉这一步（例如把 `mainFbSrgb` 硬编码成 `false`），贴图仍然在采样时被解码成线性，
但输出端不再编码，屏幕上显示的是**未编码的线性值**——画面整体明显偏暗、暗部被压死
（实测 `VK ≈ GL^2.14`，逐像素残差 < 1 LSB）。这是最容易踩的坑：数据本身是线性正确的，
只是最后一次编码丢了。

### 24.3 与 jME3 设置同步

```java
// VulkanRuntimeState 构造函数
this.mainFbSrgb = settings.isGammaCorrection();
this.linearizeSrgbImages = settings.isGammaCorrection();

// VulkanContext.initContextFirstTime()
boolean gammaCorrection = settings.isGammaCorrection();
renderer.setLinearizeSrgbImages(gammaCorrection);
renderer.setMainFrameBufferSrgb(gammaCorrection);
```

两个开关都只跟随 `AppSettings.isGammaCorrection()`（默认 `true`），与 GL 的可见行为一致：

| `gammaCorrection` | 贴图格式 | 主帧缓冲格式 | 屏幕结果 |
|---|---|---|---|
| `true`（默认） | `_SRGB`（采样解码） | `_SRGB`（写时编码） | 与 GL/ANGLE 一致 |
| `false` | UNORM（原始值） | UNORM（不编码） | 与 GL 关闭伽马时一致 |

运行时可以通过 `Renderer.setMainFrameBufferSrgb()` 覆盖主帧缓冲格式：只有**实际呈现格式**
变化时才会重建 swapchain 与管线（surface 不支持 `*_SRGB` 时两个开关映射到同一个 UNORM 格式，
此时不会重建）。`VkContext` 会在启动时打印实际选中的 UNORM/sRGB 格式，并在 surface
缺少 `*_SRGB` 时给出 WARNING——那种情况下无法做伽马编码，画面会比 GL 后端暗。

---

## 25. 延迟释放队列

### 25.1 VulkanDeferredReleaseQueue

防止 GPU 仍在使用资源时 CPU 提前销毁导致崩溃：

```
资源销毁请求 (如 deleteFrameBuffer)
  │
  ├─ 不立即销毁
  └─ 注册到 deferredReleaseQueue
      └─ 等待关联帧槽位轮转回来后真正销毁
          └─ flushForFrame(frameIndex)
              └─ 释放该帧之前注册的所有资源
```

### 25.2 线程安全实现

```java
public final class VulkanDeferredReleaseQueue {
    // 每个帧槽位一个独立的并发队列
    private final ConcurrentLinkedQueue<Runnable>[] buckets;
    
    // 注册销毁动作（线程安全）
    public void enqueue(int frameIndex, Runnable releaseAction) {
        int bucket = frameIndex % buckets.length;
        buckets[bucket].add(releaseAction);
    }
    
    // 释放指定帧槽位积累的所有资源
    public void flushForFrame(int frameIndex) {
        int bucket = frameIndex % buckets.length;
        ConcurrentLinkedQueue<Runnable> q = buckets[bucket];
        Runnable action;
        while ((action = q.poll()) != null) {
            action.run();  // 执行 vkDestroy* 等清理操作
        }
    }
    
    // 强制释放所有资源（用于 shutdown）
    public void flushAll() { ... }
}
```

**关键设计**:
- `ConcurrentLinkedQueue<Runnable>[]` 数组，长度为 `MAX_FRAMES_IN_FLIGHT` (2)
- 帧索引通过取模运算映射到桶索引，确保循环使用
- `Runnable` 封装具体的 Vulkan 销毁操作（如 `vkDestroyBuffer`、`vmaDestroyImage`）
- 无锁设计：`ConcurrentLinkedQueue` 保证多线程注册的安全性

### 25.3 与帧槽位配合

```
帧循环:
  onFrameSlotBegin(frameIndex):
    deferredReleaseQueue.flushForFrame(frameIndex)
    └─ 释放 frameIndex 槽位之前积累的所有待销毁资源
```

**使用场景**:

| 场景 | 注册时机 | 释放时机 |
|------|----------|----------|
| 交换链重建 | 旧图像/视图销毁请求 | 下一轮同槽位帧开始时 |
| 纹理失效 | `invalidateVkTexture()` | 下一轮同槽位帧开始时 |
| Mesh 更新 | 环形槽扩容/降级重建时的旧 VBO/IBO | 下一轮同槽位帧开始时 |
| 帧缓冲删除 | `deleteFrameBuffer()` | 下一轮同槽位帧开始时 |
| sRGB 切换 | 旧管线/纹理销毁 | 下一轮同槽位帧开始时 |

销毁动作抛出的异常会被计数（`VulkanDeferredReleaseQueue.failureCount()`）并进入
`[stats] dropped: releaseFailures=`，不再静默吞掉。

---

## 26. 运行时统计

### 26.1 VulkanRuntimeStats

`VulkanRuntimeStats` 提供缓存命中率、编译耗时、帧阶段耗时等指标，用于诊断性能瓶颈：

```java
public final class VulkanRuntimeStats {
    // SPIR-V 反射 / 管线布局缓存
    public long reflectionHit, reflectionMiss, frameReflectionHit, frameReflectionMiss;
    public long layoutHit, layoutMiss, frameLayoutHit, frameLayoutMiss;

    // 材质描述符缓存
    public long materialHit, materialMiss, materialSetAlloc, materialSetWrite, materialPoolGrow;
    public long frameMaterialHit, frameMaterialMiss, frameMaterialSetWrite;

    // 管线 / 着色器编译
    public long pipelineCreate, pipelineCacheHit, pipelineCreateNanos;
    public long shaderCompile, shaderCacheHit, shaderCompileNanos;

    // 每帧/累计工作
    public long descriptorSetAlloc, drawCalls, frameDrawCalls;
    public long pipelineResolveHit, pipelineResolveMiss;
    public long emptyMeshSkipped, uboBytes;

    // 缓存压力（性能信号，不算错误丢弃）
    public long materialEntryOverflow, samplerBindingOverflow;

    // Layer 3 结构占比与合并执行
    public long instanceMergeEligibleRuns, instanceMergeEligibleDraws, instanceMergeTotalDraws;
    public long autoMergedGroups, autoMergedDraws, autoInstanceRangeFallback;

    // 启动 / 持久化
    public long pipelineCacheSavedBytes, pipelineCacheLoadedBytes;
    public long runtimeInitNanos, firstFrameNanos;
    public long shaderAdaptNanos, shaderAdaptCount;

    // GPU 与 CPU 帧阶段
    public long gpuFrameNanos;
    public long frameWaitNanos, frameAcquireNanos, frameRecordNanos;
    public long frameSubmitNanos, framePresentNanos, frameBuildNanos;
    public long frameStageCount, swapchainImageCount;

    public void beginFrame() { ... }        // 重置帧级计数器
    public void onFrameStages(...) { ... }  // 累加五段 CPU 收尾耗时
    public String summary() { ... }         // [stats] 多行汇总（§34.5）
}
```

### 26.2 统计指标说明

| 指标类别 | 计数器 | 说明 |
|----------|--------|------|
| **反射缓存** | `reflectionHit/Miss` | SPIR-V 反射结果的全局缓存命中情况 |
| **布局缓存** | `layoutHit/Miss` | PipelineLayout 的缓存命中情况 |
| **材质缓存** | `materialHit/Miss` | 材质描述符集的全局缓存命中情况 |
| **材质分配** | `materialSetAlloc/Write` | 描述符集分配和写入次数 |
| **池增长** | `materialPoolGrow` | 材质描述符池扩容次数 |
| **管线** | `pipelineCreate` / `pipelineCacheHit` / `pipelineCreateNanos` | 实际创建次数、进程内命中、驱动编译耗时 |
| **着色器** | `shaderCompile` / `shaderCacheHit` / `shaderCompileNanos` | 实际编译、SPIR-V 磁盘命中、编译耗时 |
| **静态管线解析** | `pipelineResolveHit/Miss` | 值签名快路径命中率（§6.5） |
| **帧阶段** | `frameWait/Acquire/Record/Submit/Present/Build` | CPU 侧帧收尾五段 + DrawCmd 构建耗时 |
| **GPU** | `gpuFrameNanos` | 整帧 GPU 时间（§31.5） |
| **丢弃** | `[stats] dropped:` 行 | UBO 溢出 / 队列满 / copy 满 / 延迟释放失败，必须全 0 |

### 26.3 访问方式

```java
VulkanRuntimeStats stats = runtime.getStats();
long totalReflection = stats.reflectionHit + stats.reflectionMiss;
float reflectionHitRate = totalReflection > 0
    ? (float) stats.reflectionHit / totalReflection * 100f
    : 0f;

// 或直接拿可读汇总
System.out.print(stats.summary());
```

---

## 27. 调试与验证层

### 27.1 验证层

- 层名: `VK_LAYER_KHRONOS_validation`
- 自动检测可用性，不可用时降级运行
- 监听级别: ERROR + WARNING

### 27.2 Debug Utils

- 扩展: `VK_EXT_debug_utils`
- 回调: 通过 `java.util.logging` 输出，前缀 `[VK-VALIDATION][ERROR|WARN|INFO]`
  （ERROR → SEVERE、WARNING → WARNING、其余 → FINE）
- 监听级别: ERROR + WARNING
- 消息类型: `VALIDATION`
- `gpuSmoke` 把 `[VK-VALIDATION][ERROR]` 列为失败标记

### 27.3 VkDebugFlags

`VkDebugFlags` 提供编译期调试开关，控制各类详细日志输出：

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

| 标志 | 默认值 | 说明 |
|------|--------|------|
| `TRACE_VULKAN_LIFECYCLE` | `false` | Vulkan 资源的生命周期、延迟销毁以及帧调度时序日志 |
| `DISABLE_MATERIAL_CACHE` | `false` | 禁用材质描述符缓存（每次绘制都分配/写入描述符集，仅用于诊断） |
| `PIPELINE_CACHE_VERIFY` | `false`（属性 `jme3.vulkan.debug.pipelineCacheVerify`） | 每次静态管线缓存命中都重建完整 key 并断言相等（§6.5） |
| `OVERRIDE_WRITE_PLAN` | `false` | 强制覆盖反射写入计划（用于验证错绑场景） |
| `REFLECTION_COMPAT_VERBOSE_LOG` | `false` | 反射兼容路径 (hash-only) 输出详细日志 |
| `SHADER_PRINT_SOURCE` | `false` | 在控制台打印完整着色器源码（含行号和最终注入的 #define） |
| `SHADER_PRINT_ONLY_ON_ERROR` | `true` | `true`=仅编译失败时打印，`false`=编译前也打印 |
| `SHADER_CHECK_PP_BALANCE` | `false` | 编译前做 `#if`/`#endif` 配平检查 |
| `UBO_DEBUG_LOG` | `false` | UBO 调试总开关：打印每条 draw call 的 UBO 布局/绑定偏移/数据写入详情 |
| `UBO_DEBUG_MAX_FRAMES` | `5` | UBO 调试最大记录帧数，超过后自动停止 |
| `UBO_DEBUG_HEXDUMP` | `false` | UBO 调试：是否输出 uboData 浮点十六进制转储 |
| `VK_CONTEXT_INIT_LOG` | `false` | VkContext 初始化阶段日志：物理设备信息、格式选择、VMA 等 |

另有若干**属性驱动**的诊断开关（不进 `VkDebugFlags`）：

| 属性 | 作用 |
|---|---|
| `jme3.vulkan.debug.profiling` | 每帧打印 pass 数、按 mesh 实现类的 draw 分布、Layer 3 结构占比 |
| `jme3.vulkan.dumpUboLayout` | 打印每个 pipeline 的 union UBO 成员 |
| `jme3.vulkan.disableFastUboPack` | 退回旧 `UboDataPacker` 路径做 A/B |
| `jme3.vulkan.debug.autoInstanceVerify` | 合并 run 的环内存字节 vs 逐 draw 期望字节逐 float 校验（§37） |
| `jme3.vulkan.debug.formats` | 每个新 `PassKey` 打印颜色/深度格式 |
| `jme3.vulkan.present` | 覆盖 present mode（§9.8.1） |
| `jme3.vulkan.swapchainImages` | 覆盖交换链图像数量（A/B） |

### 27.4 外部调试工具推荐

代码中多处注释表明推荐使用外部工具进行深度调试：
- **RenderDoc**: 帧抓取与分析
- **Nsight Graphics**: NVIDIA GPU 性能分析
- 引擎层的 `pushDebugGroup` / `popDebugGroup` 保持空实现

---

## 28. 平台支持与原生库

### 28.1 支持的操作系统

| 平台 | 架构 | 状态 |
|------|------|------|
| Windows | x64 | 完全支持 |
| Windows | arm64 | 原生库已声明（未做运行验证） |
| Linux | x64 | 完全支持 |
| Linux | arm64 | 原生库已声明（未做运行验证） |
| macOS | x64 (Intel) | 通过 MoltenVK |
| macOS | arm64 (Apple Silicon) | 通过 MoltenVK |

> 未声明 Windows x86 / Linux arm32 native 变体；这些平台需要自行提供
> shaderc/spvc/vma 的原生库。

### 28.2 原生库清单

| 库 | 用途 |
|-----|------|
| `lwjgl` | LWJGL 核心 |
| `lwjgl-sdl` | SDL3 窗口/事件/输入 |
| `lwjgl-vulkan` | Vulkan API 绑定（Windows/Linux 用系统 loader） |
| `lwjgl-shaderc` | GLSL → SPIR-V 编译 |
| `lwjgl-spvc` | SPIR-V 反射/反编译 (SPIRV-Cross) |
| `lwjgl-vma` | Vulkan 内存分配器 |

> `lwjgl-opengl` / `lwjgl-openal` / `lwjgl-jemalloc` / `lwjgl-glfw` 不再出现在本模块的
> 依赖里；GL 相关符号仅在 jme3-lwjgl3（输入/窗口层）内部出现。

### 28.3 macOS MoltenVK

macOS 平台通过 MoltenVK 将 Vulkan API 转换为 Metal API：
- `lwjgl-vulkan` 的 `natives-macos` / `natives-macos-arm64` 包含 MoltenVK 运行时
- **SDL 需要被显式告知 MoltenVK 位置**：SDL 的 cocoa 后端只按 dyld 搜索路径找
  loader（`vulkan.framework/vulkan`、`libvulkan.1.dylib`、`MoltenVK.framework/MoltenVK`、
  `libMoltenVK.dylib`），而 LWJGL 的 `SharedLibraryLoader` 把 `libMoltenVK.dylib`
  解压到 `$TMPDIR/lwjgl_*/` 这类临时目录，两边互不可见。不做桥接时
  `SDL_CreateWindow(..., SDL_WINDOW_VULKAN)` 会失败并抛出
  `Failed to load Vulkan Portability library`（这条文案来自 SDL 的
  offscreen/cocoa/uikit 后端，字面意思和真正的加载原因没有直接关系）。
  `VulkanContext.configureSdlVulkanLoader()` 在 `SDL_InitSubSystem` 之前调用
  `VK.getFunctionProvider()`，把 `SharedLibrary.getPath()` 通过
  `SDL_HINT_VULKAN_LIBRARY` 交给 SDL；显式的 `SDL_VULKAN_LIBRARY` 环境变量或
  `-Djme3.vulkan.vulkanLibrary=<path>` 优先，LWJGL 解析失败时只记 warning 并保留
  SDL 自己的搜索行为。Windows/Linux 上同一调用只是把系统 loader
  （`vulkan-1.dll` / `libvulkan.so.1`）原样转发，行为不变。
- **块压缩格式不能当渲染目标**：Metal 对 `MTLPixelFormatBC3_RGBA_sRGB` 的
  color render target 会直接抛出 `Render Pipeline Descriptor Validation` 断言
  （`... is not color renderable`），进程随即终止。后端在
  `VulkanRuntimeFacade.getPassKey()` 里按设备格式能力提前拦截并给出纹理/着色器上下文
  （§21.6）；把 DDS 纹理直接挂到 `FrameBuffer` 上属于应用侧错误。
- **压缩纹理的 mip 链不能用 blit 重算**：`VkTextureFactory` 过去在上传完自带
  mip 链的 DDS 后仍会调用 `vkCmdBlitImage` 重算一遍，而 BC/ETC 没有 `BLIT_DST`。
  这条非法用法在 MoltenVK 上同样表现为上一条的 Metal 断言（blit 走 render pass
  实现，压缩目标成了 color attachment），于是"加载带 mip 的地形 DDS 就崩"。
  现在只有 `generateMipLevels > 1`（没有上传链且格式支持 blit）才会生成 mip，
  上传链原样保留；`VulkanDdsTest` 是回归用例（§29.1）。
- **primitive restart 恒定开启**：Metal 无法关闭 primitive restart，MoltenVK 因此对
  `primitiveRestartEnable = VK_FALSE` 的每个管线打印
  `[mvk-warn] ... Metal does not support disabling primitive restart.`。
  `VulkanPipeline` 统一声明为 `true`（list 拓扑无影响），日志不再刷屏。

---

## 29. 测试用例

### 29.1 可运行 demo（`src/test/java/com/jme3/lwjgl/test/`）

全部 demo 都支持 `-Djme3.vulkan.demo.frames=N` 自动退出与
`-Djme3.vulkan.demo.validation=true` 校验层开关。

`gpuSmoke` 清单共 **45 个** demo（`GpuSmokeRunner.DEMOS`）：

| 分组 | 测试类 | 覆盖内容 |
|------|--------|----------|
| 冒烟/上下文 | `VulkanSmokeTest` / `VulkanHelloTest` | 最小可渲染路径；`SimpleApplication`（应用侧零渲染代码，含 FlyCam/StatsAppState） |
| 上下文回归 | `VulkanContextRestartTest` / `VulkanContextResizeTest` | 重启后 Renderer 身份不变；resize 后 renderArea 跟随 swapchain 真实尺寸 |
| 标准材质 | `VulkanStockUnshadedTest` / `VulkanStockLightingTest` / `VulkanStockPbrTest` / `VulkanStockPbrIblTest` / `VulkanStockSkyTest` / `VulkanStockShaderNodesTest` | stock `Common/MatDefs/**` 零改动适配、IBL、ShaderNodes |
| 渲染目标 | `VulkanRttTest` / `VulkanMrtTest` / `VulkanMsaaTest` / `VulkanMainMsaaTest` / `VulkanShadowTest` | RTT、MRT、离屏 MSAA resolve、主窗口 MSAA、深度-only 阴影图 |
| 离屏回读 | `VulkanOffscreenReadbackTest` / `VulkanCubeMapRtTest` | 离屏 viewport 后立刻回读；空 CubeMap 6 面渲染 + 按 face 回读 |
| 状态与格式 | `VulkanStencilWireframeTest` / `VulkanInterleavedMeshTest` / `VulkanUboTest` | 模板/线框、交错顶点、应用 UBO |
| 纹理 | `VulkanDdsTest` / `VulkanDynamicTextureTest` / `VulkanSamplerArrayTest` | BC1 + 完整 mip 链、`Image.setUpdateNeeded()` / `Texture.setImage`、采样器数组 |
| 批次 | `VulkanInstancingTest` / `VulkanFilterTest` | 实例化、`FilterPostProcessor` |
| 后处理/粒子/水面 | `VulkanBloomTest` / `VulkanParticleTest` / `VulkanWaterTest` | Bloom、粒子（Triangle，非点精灵）、WaterFilter |
| 延迟渲染 | `VulkanDeferredTest` | G-buffer MRT → 全屏合成（测试专用 matdef，§35.6） |
| 地形 | `VulkanTerrainTest` | `TerrainQuad` 多 LOD + `Terrain.j3md` splatting，断言 LOD 索引真的重传 |
| 曲面细分 | `VulkanTessellationTest` | VS → TCS → TES → FS，`Mesh.Mode.Patch` + `patchControlPoints=4` |
| 几何着色器 | `VulkanGeometryShaderTest` | VS → GS → FS；无 `Caps.GeometryShader` 时 `[skip]` 退出 |
| 五阶段 | `VulkanTessGeomTest` | VS → TCS → TES → GS → FS |
| GPU 计时 | `VulkanGpuTimerTest` / `VulkanPerStepGpuTimerTest` | 整帧 + per-task 计时；重/轻两个步骤必须得到不同且有序的耗时 |
| 低层 API | `VulkanAuroraTest` / `VulkanMultiSetTextureTest` / `VulkanMultiSetTextureTest1` / `VulkanVariantTest` / `VulkanDynamicResourceScaleTest` / `VulkanUpdateBufferDataTest` | 原生 Vulkan 着色器、多纹理绑定、动态资源、`updateBufferData` |
| 回归探针 | `VulkanMaterialCacheProbeTest` / `VulkanParityTest` | 材质缓存键回退即 exit 1；逐像素 parity（默认 checksum 模式） |
| 计算（可自跳过） | `VulkanComputeTest` / `VulkanSSBOTest` | 无 `Shader.ShaderType.Compute` 时打印 `[skip]` 并 `stop()` |

不在 `gpuSmoke` 清单中的基准/探针：

| 类 | 用途 |
|---|---|
| `VulkanDrawScaleBenchTest` | draw 规模阶梯基准（same/mixed/shared × N） |
| `VulkanDynamicMeshBenchTest` | 动态网格上传（updateData vs replace）基准 |
| `VulkanInstanceMergeProbeTest` | Layer 3 shared/rts 采样场景与碎片化旋钮（§37） |
| `DemoTextures` | 测试资源辅助类 |

### 29.2 JUnit 测试（`src/test/java/com/jme3/renderer/vulkan/`）

`.\gradlew test` 全部 CPU-only。除早期覆盖（`ShaderPipelineTest` 真实编译
`Common/MatDefs/**`、`VulkanCapsTest`、`PassKeyTest`、`VkPipelineKeyTest`、
`UboPackingTest`、`VkFormatsTest`、`VertexDataConverterTest`、`MipmapLevelsTest`、
`FrontendStateTrackerTest`、`VertexLayoutResolverTest`、`ShaderNodesPipelineTest`）
外，还包括：

| 测试类 | 覆盖 |
|---|---|
| `AutoInstanceMergeRuleTest` | Layer 3 合并谓词全集 |
| `VkDeviceSelectorTest` | 设备索引/名称匹配 |
| `DropCountersTest` | `[stats] dropped:` 计数语义 |
| `MeshBufferStateTest` / `MeshRefreshDecisionTest` | 动态网格四态决策 |
| `ParityDiffTest` | parity 图像比较 |
| `SamplerArrayReflectionTest` | 采样器数组反射 + layout signature |
| `VulkanTextureManagerUpdateTest` | 纹理原地重传 vs 重建 |
| `RuntimeTimeBaseTest` | `g_Time` 来源（jME Time vs 后端 elapsed） |
| `PointSpriteGuardTest` | POINT_SPRITE 诊断正反用例 |
| `ShaderAdapterDiskCacheTest` / `ShaderAdapterDiskCacheKeyTest` / `SpirvDiskCacheTest` | 两层磁盘缓存键/损坏回退 |
| `SrgbDefineInjectionTest` | sRGB define 注入 |
| `TextureFingerprintTest` | 单元 3..15 指纹 |
| `VulkanPipelineCacheStoreTest` | blob 头校验/清理 |
| `VKRendererRebindTest` | 上下文重启后的 Renderer 重绑 |
| `VulkanCapsTest` / `VulkanRuntimeOptionsTest` | Caps 条件声明、属性解析 |
| `WindowHostContractTest` | `WindowHost` 不泄漏 `LwjglWindow` 类型 |

### 29.3 GPU 冒烟

`.\gradlew gpuSmoke` 为每个 demo 起独立 JVM（默认 `frames=60`、
`validation=true`、`requireValidation=true`），日志写入 `build/gpu-smoke/`。
失败判定：

- 非 0 退出、超时
- 日志命中 `Validation Error` / `[VK-VALIDATION][ERROR]` / `VK_ERROR` /
  `Exception in thread` / `AssetNotFoundException`
- `[stats] dropped:` 行任一计数器 > 0
- 未打印 `[skip]` 却提前退出（compute/GS 能力缺失时的合法跳过）

`-PgpuSmokeOnly=A,B` 只跑指定 demo，`-PgpuSmokeFrames=N` 调整帧数。

---

## 30. 着色器资源文件

### 30.1 资源目录结构（当前实际布局）

```
src/main/resources/
└── com/jme3/asset/Vulkan.cfg          # Vulkan 资产配置

src/test/resources/
├── TestJ3md/                          # 仅测试使用的自定义 matdef
│   ├── Aurora.{j3md,vert,frag}        # 手写 Vulkan 原生着色器（VULKAN_NATIVE 快速路径）
│   ├── MRT.{j3md,vert,frag}           # 多渲染目标
│   ├── UboBuffer.{j3md,vert,frag}     # 应用 UBO
│   ├── SamplerArray.{j3md,vert,frag}  # 采样器数组
│   ├── DeferredGBuf.* / DeferredShade.* # 延迟渲染 G-buffer + 合成
│   ├── Geom/SimpleGeom.*              # 几何着色器
│   └── Tess/SimpleTess.* / TessGeom/FiveStage.*  # 细分与五阶段
├── Textures/test_bc1_mips.dds         # DDS/BC1 + 完整 mip 链
└── parity/main-1280x720.png           # parity 参考图
```

后端**不再**自带 `VkCommon/` 资源树：原先的 195 个 `VkCommon/MatDefs/**`、
`VkCommon/ShaderLib/**`、`VkCommon/Textures/**` 已全部删除，标准材质直接使用
jME3 核心包里的 `Common/MatDefs/**` 与 `Common/ShaderLib/**`。

### 30.2 标准 jME3 着色器的复用

| 资源 | 来源 | 说明 |
|------|------|------|
| `Common/MatDefs/**` | `jme3-core` | 不做任何修改，运行时由 §30.3 的适配流水线转换 |
| `Common/ShaderLib/**`（含 `GLSLCompat.glsllib`） | `jme3-core` | 同上；`#include` 由 jME3 的 AssetManager 展开 |
| `TestJ3md/Aurora.*` 等 | 本仓库 `src/test/resources` | 手写的 Vulkan 原生着色器（含 `layout(set=…)`，跳过适配）。当前包括 `Aurora`、`SamplerArray`、`Deferred*`、`Geom/SimpleGeom`、`Tess/*`、`TessGeom/*` |
| `TestJ3md/{MRT,UboBuffer}.*` | 本仓库 `src/test/resources` | 测试 MRT 与应用 UBO 专用 |

> 已被删除的历史文件：`VK*` 系列 matdef（`VKLighting`/`VKUnshaded`/`VKPreShadow`…）、
> `VKGLSLCompat.glsllib` 等 `VK` 前缀 glsllib、`org/lwjgl/demo/vulkan` 示例着色器。
> 如果沿用旧文档去引用它们，会在启动时得到 `AssetNotFoundException`。

### 30.3 着色器适配流水线（VulkanShaderAdapter）

`VulkanShaderAdapter` 不再继承 `Glsl300ShaderGenerator`，也不生成新源码；它把
**jME3 的 GLSL 原样**改写成可在 Vulkan 上编译的形式：

```
原始 jME3 GLSL（#version 100/150/300 …，允许默认块 uniform）
  │
  ├─ 1. GlslToSpirv.compileOpenGl : Shaderc，OpenGL 4.5 target（允许默认块 uniform）
  │
  ├─ 2. SpirvCrossGlsl     : SPIR-V → SPIRV-Cross → 规范化 GLSL 450
  │
  ├─ 3. VulkanShaderNormalizer
  │      ├─ 并集 UBO 移到 layout(set = 0, binding = 0)（std140，剔除未被引用成员）
  │      ├─ 采样器统一到 layout(set = 1, binding = N)
  │      ├─ 按名字重排 in/out location（顶点 ↔ 片元对齐）
  │      ├─ 多个片元输出按声明顺序分配 location = 0..N-1（MRT）
  │      ├─ per-object uniform 可分区到 push_constant（§14.2b）
  │      └─ autoInstance 开启时 union UBO → `readonly buffer` SSBO（§37）
  │
  └─ 4. GlslToSpirv.compileVulkan（Vulkan 1.2 target）→ SPIR-V → 反射（§11.3）
```

跳过条件：任一阶段源码里已经出现 `layout(set = ...)` 或手工 `#define VULKAN_NATIVE`
（即本仓库的 `TestJ3md/Aurora.*`），直接走 Vulkan 原生快速路径。

开关：`-Djme3.vulkan.shaderAdapter=false` 可整体关闭适配（此时只接受已经是
Vulkan 原生的着色器）。失败时 `GlslToSpirv` 会打印出错的源码，便于定位。

#### 30.3.1 两层磁盘缓存（冷启动优化）

适配流水线的每一步都是确定性的，因此结果可以跨进程复用。实现分两层，
都放在同一个缓存根目录下（见 §34.4）：

| 层 | 类 | 目录 | 键 | 省掉的成本 |
|---|---|---|---|---|
| ① 适配结果 | `ShaderAdapterDiskCache` | `adapter/adapter-v5-<sha256>.bin` | `(schema=5, vert, tesc, tese, geom, frag)` | Shaderc(OpenGL 4.5) + SPIRV-Cross + 规范化（约 660 ms / 3 组 PBR 材质） |
| ② 最终 SPIR-V | `SpirvDiskCache` | `spv/spv-v5-<stage>-<sha256>.spv` | `(schema=5, stage, 适配后 GLSL)` | Shaderc(Vulkan 1.2) 最终编译（约 590 ms / 6 阶段） |

命中 ① 时 `VulkanShaderAdapter.adapt()` 直接返回缓存结果；命中 ② 时
`VulkanShaders` 用缓存 SPIR-V 建 `VkShaderModule`，完全跳过编译。
两者都校验内容（① 魔数+版本，② SPIR-V magic + 长度 4 字节对齐），
损坏条目会被删除并回退到重新生成。`VulkanCacheDirectory` 统一解析根目录。
① 最多保留 512 条 / 单条 4 MB，② 最多 1024 条 / 单条 8 MB，超限按 mtime 删除。

实测（RTX 3070 Ti，`VulkanStockPbrTest` 20 帧，`-Djme3.vulkan.stats=true`）：

| 指标 | 首次运行 | 二次运行 |
|---|---|---|
| GLSL 适配 | 695 ms（3 次） | **10.7 ms（3 次磁盘命中）** |
| 最终 SPIR-V 编译 | 589 ms（6 次） | **0 ms（6 次命中）** |
| init → 首帧 | 2334 ms | **1071 ms（−54%）** |

### 30.4 ShadercUtil (着色器编译工具)

`ShadercUtil` 封装 Shaderc 着色器编译和 SPIR-V 生成：

```
ShadercUtil.glslToSpirvFromString(source, virtualPath, stage)
  │
  ├─ 1. 创建 Shaderc 编译环境
  │   └─ shaderc_compile_options_set_target_env(VULKAN, SPIR_V_1_4)
  │
  ├─ 2. 配置编译选项
  │   ├─ 目标: Vulkan 1.2 / SPIR-V 1.4
  │   ├─ 优化: 无优化（保留变量名用于反射）
  │   └─ 包含路径: 解析 #include 指令
  │
  ├─ 3. 编译
  │   └─ shaderc_compile_into_spv()
  │
  ├─ 4. 错误处理
  │   ├─ 编译失败 → 输出错误日志 + 抛出异常
  │   └─ 可选: SHADER_CHECK_PP_BALANCE 检查 #if/#endif 平衡
  │
  └─ 5. 返回 SPIR-V ByteBuffer
```

**关键配置**:
- 目标环境: `VULKAN` / `SPIR_V_1_4`
- 优化级别: 无优化（`shaderc_optimization_level_zero`），确保反射能获取完整变量名
- 可选功能: `SHADER_PRINT_SOURCE` 打印最终源码，`SHADER_CHECK_PP_BALANCE` 检查预处理指令平衡

**GLSL 源码禁止走 `MemoryStack`**: LWJGL 的线程本地 `MemoryStack`（`Configuration.STACK_SIZE`，
默认 64 KiB）不会扩容，`nmalloc` 越界即抛 `OutOfMemoryError: Out of stack space.`。
`shaderc_compile_into_spv` 的 `CharSequence` 重载会用 `stack.nUTF8()` 把整份源码编码到栈上，
而 `Common/MatDefs/Light/PBRLighting.frag` 展开 `#import` 后已有 58,609 字节（约 57 KiB，
实测值，jme3-core 3.10.0-beta3），再叠加 defines 就吃掉约 90% 的栈；再多几 KB（更多 defines、
`ShaderNodes` 生成的代码或更大的自定义片元）就会在
`SinglePassAndImageBasedLightingLogic` 的首次编译处直接崩溃。
因此 `GlslToSpirv.compile`（OpenGL/Vulkan 两次语义编译）与
`ShadercUtil.glslToSpirvFromString`（raw 路径）都改为：

```java
ByteBuffer src = memUTF8(finalSource, false);   // 堆外，不在栈上
try (MemoryStack stack = MemoryStack.stackPush()) {
    res = shaderc_compile_into_spv(compiler, src, kind,
            stack.UTF8("frag.glsl"), stack.UTF8("main"), options);  // 只有几十字节上栈
} finally {
    memFree(src);
}
```

编码后的字节与旧的 `CharSequence` 重载完全一致，所以 SPIR-V 输出不变，
`ShaderAdapterDiskCache` / `SpirvDiskCache` 的 `SCHEMA_VERSION` 无需递增。
`ShaderPipelineTest.largeShaderSourcesAreNotLimitedByTheThreadStack` 用 > 96 KiB 的源码守住该回归。
用户侧的临时规避手段是加大 LWJGL 栈（`-Dorg.lwjgl.system.stackSize=256`，单位 KiB），
但这只是绕过，不是修复。

---

## 31. 设计决策与权衡

### 31.1 为什么选择 SDL3 而非 GLFW

| 维度 | GLFW | SDL3 |
|------|------|------|
| Vulkan 支持 | 原生 | 原生 |
| 游戏手柄 | 基础 | 完整 (SDL_GameController) |
| 跨平台一致性 | 良好 | 更优 |
| 事件模型 | 回调式 | 轮询式 (更灵活) |
| 维护活跃度 | 中等 | 高 |

### 31.2 为什么使用 Dynamic Rendering

- 无需创建 `VkRenderPass` 和 `VkFramebuffer` 对象
- 减少 API 调用开销
- 更灵活的附件配置
- Vulkan 1.3 核心 / KHR 扩展

### 31.3 为什么使用 SPIR-V 反射而非手动绑定

- 着色器修改后无需手动同步 Java 端的绑定代码
- 自动提取 set/binding 布局，减少人为错误
- 支持任意复杂的着色器资源结构
- UBO 成员偏移量自动计算

### 31.4 为什么 MAX_FRAMES_IN_FLIGHT = 2

- 平衡 CPU-GPU 并行度与内存占用
- 2 帧在飞足以隐藏 CPU 提交延迟
- 更多帧在飞会增加延迟和显存消耗

### 31.5 为什么不实现 GPU Profiling

代码中多处注释说明：
```
// 这是 JME3 引擎自带的 GPU 时间线分析器。
// 在 Vulkan 中实现需要使用 VkQueryPool 写 Timestamp，
// 还要处理乱序队列同步，性价比极低。
// 现代开发应直接使用 RenderDoc 或 Nsight 等外部工具。
```

**现状（与上面注释不同）**：后端已经实现 **per-task** 的 GPU 计时，
由 `runtime/GpuTaskProfiler` 承担（`Caps.GpuTimerQuery` + `Renderer.startProfiling/stopProfiling/getProfilingTime`）。

- `VkContext.initTimestampQueries` / `beginFrameTimestamps` / `endFrameTimestamps` /
  `readFrameTimestamps` 负责**整帧**耗时：每个 frame slot 占一对 timestamp query
  （`timestampBase(slot) = slot * 2`），`DefaultFrameRecorder` 在帧首/帧尾各写一个，
  结果通过 `VulkanRuntime.getStats().gpuFrameNanos` 暴露。
- `GpuTaskProfiler` 负责**每个 profiler task** 的耗时：每个 slot 有
  `capacity × 2` 个 query（`capacity` 默认 128，创建失败时逐级减半到 8），
  帧开始用 `vkCmdResetQueryPool` 清空该 slot 区间。
- `Renderer.startProfiling(taskId)` 只是把 id 记到 `DrawQueue.activeProfileTask`；
  随后入队的每个 `DrawCmd` 都带上 `profileTaskId`。帧末 `DefaultFrameRecorder`
  按**实际录制顺序**（pass → opaque → transparent）找出每个 task 的首/末个 draw，
  由 `DrawExecutor` 在它们前后写 `vkCmdWriteTimestamp`
  （开始用 `TOP_OF_PIPE`，结束用 `BOTTOM_OF_PIPE`）。
- 因此嵌套步骤（帧 ⊃ 视口 ⊃ bucket）时间天然重叠；没有 draw 的步骤
  （如 `ProcessQueues`）不写 query，`isTaskResultAvailable` 返回 `false`，
  jME 面板显示 `0.00`，**不再**把整帧时间复制到每一行。
- 结果晚 1~2 帧：`VulkanFrameDriver` 等到该 slot 的 fence 后才
  `collectGpuTimestamps(slot)` → `GpuTaskProfiler.collect(slot)`（按 task 成对
  `vkGetQueryPoolResults`，避免某个 query 未写导致整段 `VK_NOT_READY`）。
- 没有任何 draw 的步骤（`ProcessQueues`/`ProcessInput` 之类）不会写 query，
  但 `startProfiling` 会把 id 记进 `DrawQueue.declaredProfileTasks`，采集时给这些
  id 一个 0 值结果并标记为“可用”，这样 `DetailedProfiler` 的 id 池才会正常回收；
  否则池子每帧耗尽后会重复分配同一批 id，多个步骤会共享同一对 query。
- 想看当前的 pass/draw 划分时用 `-Djme3.vulkan.debug.profiling=true`。

关键约束：**某个 slot 的 query 只有在它自己的那帧提交并从 fence 返回之后才能读**。
两个 in-flight fence 创建时就带 `VK_FENCE_CREATE_SIGNALED_BIT`，所以启动后的前两帧
`vkWaitForFences` 会立即返回，此时 query 还没有被 `vkCmdResetQueryPool` 过（reset 写在
尚未提交的命令缓冲里），读它就是 API 误用（validation layer 报
`query not reset`）。因此 `VulkanFrameDriver` 在 `vkQueueSubmit` 成功后调用
`markGpuTimestampsSubmitted(slot)`，`readFrameTimestamps` 对还没提交过的 slot 直接返回 0，
首帧耗时统计为空是预期行为（60 帧的 `VulkanGpuTimerTest` 会得到约 58 个样本）。
`gpuSmoke` 把 `[VK-VALIDATION][ERROR]` 也列为失败标记，防止这类问题重新溜过（VVL 的
前缀是 `[VK-VALIDATION][ERROR]`，旧的 `validation error` marker 匹配不到）。

### 31.6 透明物体深度处理

深度测试/写入**直接跟随 jME 的 `RenderState`**，后端不再对
`blendMode != Off` 额外强制关闭深度（旧版曾这样做，会覆盖应用显式配置）：

```java
// VkPipelineKey 直接保存 RenderState 的 depthTest/depthWrite
boolean hasDepth = key.passKey.depthFormat != VK_FORMAT_UNDEFINED;
boolean depthTest = hasDepth && key.depthTest;
boolean depthWrite = hasDepth && key.depthWrite;
```

是否透明只影响 **DrawQueue 分类**（`blend != Off` → transparent 列表，保持提交顺序）
与 Layer 3 合并资格，不影响管线深度状态。需要特定透明行为时由材质
`additionalRenderState` 自行声明，与 GL 后端一致。

### 31.7 动态 Mesh 更新处理

`VKRenderer.renderMesh()` 不再逐 buffer 调用 `updateBufferData(vb)`，而是先
`meshManager.refresh(mesh)` 统一处理（§15.5）：

```java
// 1. 丢弃空网格（BitmapText 未使用的 atlas page）
if (mesh.getVertexCount() == 0) { stats.emptyMeshSkipped++; return; }

// 2. 同步两类“数据变了”
VkMeshGpu gpu = runtime.refreshMeshBuffers(mesh);
//   - 同一 VertexBuffer.updateData() → 写当前帧环形槽
//   - clearBuffer+setBuffer / 索引整体替换 → MeshBufferState 四态决策

// 3. 直接用刷新后的 GPU 句柄构建 DrawCmd（省一次 MeshKey 查找）
DrawCmd dc = drawCmdBuilder.build(mesh, lod, count, instanceData, snap, gpu);
```

BitmapText、粒子系统、地形 LOD 等频繁修改 NIO Buffer 的场景通过此机制同步；
`refresh()` 在无缓存/降级/重建时返回 null，此时 `build` 回退到内部查找。

---

## 32. 架构重构记录（v3.10.0-SNAPSHOT）

### 32.1 包结构重组

| 变更 | 说明 |
|------|------|
| `frame/` → `render/` | 帧渲染相关类重命名包，`DrawQueue` 从 `queue/` 移入 |
| `context/` → `window/` | 窗口系统类（`VulkanContext`、`SdlWindow`）从 context 拆出 |
| `binding/api|cache|impl|provider/` → `binding/` | 扁平化，去除 4 层子包 |
| `resource/` → `resource/` + `resource/manager/` + `descriptor/` | God 包拆分为工厂 + 管理器 + 描述符三层 |
| **独立工程**（`0.0.4` 起） | 从 jMonkeyEngine 仓库拆出；移除 `com.jme3.system.**` 与 `com.jme3.input.lwjgl.**` 的本仓库实现，入口收敛到 `com.jme3.renderer.vulkan`；窗口宿主以 `WindowHost` 收口 |
| `system/lwjgl/Sync` → `renderer.vulkan.util.FrameLimiter` | 帧率限制器随工程迁入 |
| 发布方式 | 二进制 jar（`io.github.icyboxs:jme3-lwjgl3-vulkan`），sources/javadoc 为占位包 |

### 32.2 面向接口设计

| 接口 | 实现 | 包 |
|------|------|-----|
| `MeshManager` | `VulkanMeshManager` | `resource/manager/` |
| `TextureManager` | `VulkanTextureManager` | `resource/manager/` |
| `SamplerManager` | `VulkanSamplerManager` | `resource/manager/` |
| `FrameBufferManager` | `VulkanFrameBufferManager` | `resource/manager/` |
| `RenderTargetManager` | `VulkanRenderTargetManager` | `resource/manager/` |
| `MaterialManager` | `VulkanMaterialManager` | `resource/manager/` |
| `BufferObjectManager` | `VulkanBufferObjectManager` | `resource/manager/` |
| `PipelineManager` | `VulkanPipelineManager` | `resource/manager/` |

`VulkanRuntimeState` 的管理器字段已改为 **private + 接口类型 + getter/setter**，
调用方（Facade、Runtime、Lifecycle）统一通过接口访问，解耦具体实现。

### 32.3 提取与拆分

| 提取的类 | 源类 | 新包 |
|----------|------|------|
| `ShadercUtil` | `VKUtil` | `util/` — Shaderc 编译相关方法独立 |
| `GlslToSpirv` | `VulkanShaderAdapter` 内部 | `shader/` — 两次语义编译入口 |
| `VkDeviceSelector` | `VkContext` | `context/` — 设备选择/扩展检查/格式探测 |
| `PixelReader` | `VkTextureFactory` | `resource/` — GPU→CPU 像素回读 |
| `VkFormats` | 各资源类分散映射 | `resource/` — 唯一 `Image.Format` ↔ `VkFormat` 映射 |
| `VkPushConstantLayout` | `VkUboLayout` | `resource/` — per-object push constant 布局 |
| `VertexDataConverter` | 各上传路径 | `resource/manager/` — 顶点去交错/归一化 |
| `MaterialResolvePlan` | `DrawCmdBuilder` | `cmd/` — 材质颜色/纹理/Uniform 解析 |
| `TextureFingerprint` | `DrawCmdBuilder` 内联 | `cmd/` — 单元 3..15 指纹（C7b） |
| `MaterialSetKey` / `FrameSetKey` | `PlanDrivenSetResolver` | `binding/` — 顶层缓存键 |
| `ShaderAdapterDiskCache` / `SpirvDiskCache` | 新增 | `shader/` — 两层磁盘缓存 |
| `VulkanCacheDirectory` / `VulkanPipelineCacheStore` | 新增 | `util/` — 缓存目录与管线 blob |
| `GpuTaskProfiler` | `VkContext` 内联 query | `runtime/` — per-task GPU 计时 |
| `FrameLimiter` | `system/lwjgl/Sync` | `util/` — CPU 帧率限制 |
| `WindowHost` | 新增 | `window/` — 窗口宿主契约 |

### 32.4 构造函数注入

| 类 | 变更 |
|-----|------|
| `VKRenderer` | 构造函数改为 `(VulkanRuntime, DrawCmdBuilder, DefaultDescriptorSetBinder)`，`DrawExecutor` 和 `DefaultFrameRecorder` 由构造器内部组装。子组件在 `VulkanContext.createContext()` 中创建并注入。 |

---

## 33. 设备能力与数据映射

### 33.1 能力来源：VulkanDeviceLimits

`VkContext` 在 `vkGetPhysicalDeviceProperties` 之后立刻把
`VkPhysicalDeviceLimits` 拷贝成不可变的 `VulkanDeviceLimits`（纯 Java 对象），
原因有两个：本地结构体必须马上释放；`VulkanCaps` 要能在无 GPU 的单测里验证。

```
VkPhysicalDeviceProperties
  └─ VkPhysicalDeviceLimits
       ↓  VkContext（一次性拷贝，随后 props.free()）
     VulkanDeviceLimits（final 字段）
       ↓  VulkanCaps.populate(caps, limits, device)
     jME Renderer.getCaps() / getLimits()
```

### 33.2 Limits 映射表

| jME Limits | 来源 | 换算 / 夹逼 |
|---|---|---|
| `TextureSize` | `maxImageDimension2D` | 直接 |
| `CubemapSize` | `maxImageDimensionCube` | 直接 |
| `RenderBufferSize` | `maxFramebufferWidth/Height` | 取两者较小值 |
| `FrameBufferAttachments` / `FrameBufferMrtAttachments` | `maxColorAttachments` | 直接 |
| `FrameBufferSamples` / `ColorTextureSamples` / `DepthTextureSamples` | `framebufferColorSampleCounts ∩ framebufferDepthSampleCounts` | 取最高 2 的幂，且不超过 8（已验证路径）；主窗口实际采样数见 `mainSampleCount` |
| `VertexAttributes` | `maxVertexInputAttributes` | 直接 |
| `VertexTextureUnits` / `FragmentTextureUnits` | `maxPerStageDescriptorSamplers` | 夹逼到 32（Vulkan 常报 1048576 = 无限制） |
| `VertexUniformVectors` / `FragmentUniformVectors` | `maxUniformBufferRange / 16` | 夹逼到 [256, 16384] |
| `UniformBufferObjectMaxBlockSize` | `maxUniformBufferRange` | 直接 |
| `ShaderStorageBufferObjectMaxBlockSize` | `maxStorageBufferRange` | uint32 → `Integer.MAX_VALUE`（避免溢出成 -1） |
| `TextureAnisotropy` | `maxSamplerAnisotropy` | 四舍五入，最小 1 |
| `UniformBufferObjectMax*Blocks` / `ShaderStorageBufferObjectMax*Blocks` | `maxPerStageDescriptor*Buffers` | 夹逼到 32 |

设备特性 → Caps：

| 特性 | Cap |
|---|---|
| `tessellationShader` | `Caps.TesselationShader` |
| `geometryShader` | `Caps.GeometryShader` |
| `maxSamplerAnisotropy > 1` | `Caps.TextureFilterAnisotropic` |
| `timestampValidBits > 0` | `Caps.GpuTimerQuery`（`VkContext` 另需成功创建 query pool） |

`Caps.FrameBufferMultisample` 只在设备真正支持多于一种采样数时声明；无设备时
（离线单测）回退到 `VulkanDeviceLimits.conservativeDefaults()`，数值与旧版硬编码一致。

### 33.2.1 已声明的 Caps 与刻意不声明的项

| 已声明 | 依据 |
|---|---|
| `TextureArray` | `VulkanTextureManager`/`VkTextureFactory` 支持 2D 数组（含逐层上传） |
| `FloatTexture` / `HalfFloatTexture` / `IntegerTexture` / `PackedFloatTexture` / `SharedExponentTexture` | `VkFormats` 映射了 `RGB16F`/`RGBA32F`/`R8I..RGBA32UI`/`RGB111110F`/`RGB9E5` |
| `TextureCompressionS3TC` / `RGTC` / `BPTC` / `ETC1` / `ETC2` | `VkFormats` 映射 BC1-3/BC4-5/BC6H-7/ETC1-2 |
| `Depth24` / `Depth32` / `FloatDepthBuffer` / `PackedDepthStencilBuffer` | `VkFormats` 映射 `Depth24`→`D24S8`、`Depth32F`→`D32_SFLOAT` |
| `FrameBufferBlit` | `copyFrameBuffer`/mip 生成走 `vkCmdBlitImage` |
| `SeamlessCubemap` | Vulkan 核心行为 |
| `TextureShadowCompare` | 采样器 `compareEnable`（阴影比较） |
| `Srgb` | 交换链/纹理均支持 `_SRGB` |
| `UniformBufferObject` / `ShaderStorageBufferObject` | UBO/SSBO 描述符路径 |
| `IntegerIndexBuffer` | 16/32 位索引 |
| `VertexBufferArray` / `MeshInstancing` | 多 VBO / 实例化输入 |
| `TextureFilterAnisotropic` | **条件声明**：仅当设备 `maxSamplerAnisotropy > 1`（此时 `VkContext` 也启用了 feature） |
| `TesselationShader` / `GeometryShader` | **条件声明**：设备特性 `tessellationShader` / `geometryShader` 可用时（MoltenVK 上 GS 通常缺失） |
| `Multisample` | **条件声明**：主窗口 `mainSampleCount > 1`（§35.5） |
| `FrameBufferMultisample` | 设备支持多于一种采样数时声明（离屏 FBO MSAA） |

| 刻意不声明 | 原因 |
|---|---|
| `TextureMultisample` | 不支持 `sampler2DMS` 多重采样纹理采样 |
| `TextureBuffer` | 不支持 uniform texel buffer |
| `FloatColorBuffer*` / `HalfFloatColorBuffer*` | 浮点颜色附件未经验证，等有对应 demo 再声明 |
| `ColorBufferFloat`（全精度 FBO 混合） | 未声明 `shaderFloat64`/float blend 相关特性 |

### 33.3 格式映射：VkFormats

`VkFormats` 是唯一的 jME `Image.Format` ↔ `VkFormat` 映射点，覆盖：

- 8-bit：`Luminance8`/`Luminance8Alpha8`/`RGB8`/`RGBA8`/`BGR8`/`ABGR8` 及其 sRGB 变体
- 浮点：`RGB16F`/`RGBA16F`/`RGB32F`/`RGBA32F`/`R16F`/`RG16F`…
- 打包：`RGB111110F`、`RGB9E5`、`RGB5A1`
- 整数：`R8I`…`RGBA32UI`
- 压缩：`DXT1/3/5`（BC1/2/3）、`BC4`/`BC5`（RGTC）、`BC6H`、`BC7`、`ETC1/2`
- 深度：`Depth16`/`Depth24`/`Depth32F`、`Depth24Stencil8`

`formatSupportsStorage()` 只为普通 unorm/float 格式开启 `STORAGE_IMAGE`；
`canGenerateMipmaps()` 排除压缩/打包格式（它们必须上传完整 mip 链）。
mip 生成只在上传链缺失、且 `MinFilter` 需要 mip 时才发生（`generateMipLevels > 1`）：
DDS 等自带 mip 链的图像按文件内容原样上传，不再被 `vkCmdBlitImage` 重算
（块压缩格式没有 `BLIT_DST`，重算属于非法用法）。

### 33.4 顶点数据转换：VertexDataConverter

上传时把 jME 的顶点缓冲**去交错**成紧密 float32（保留 `Type.InstanceData` 的
instance rate），支持：

`VertexBuffer.getStride()/getOffset()`、`Type.InterleavedData`、归一化
`Byte`/`Short`/`Int`、`Half`、`Double`。

管线侧（`VulkanPipeline`）把宽于 vec4 的属性（如 `mat4 inInstanceData`）拆成连续
多个 vec4 attribute description。

---

## 34. 入口与运行时选项

### 34.1 三种接入方式

| 方式 | 代码 | 说明 |
|---|---|---|
| 启动器 | `java -cp ... com.jme3.renderer.vulkan.VulkanLauncher <AppMain>` | 不改应用代码 |
| 一行设置 | `settings.setCustomRenderer(VulkanContext.class)` | 或 `VulkanRuntimeOptions.apply(settings)` |
| 系统委托 | `JmeSystem.setSystemDelegate(new VulkanSystemDelegate())` | 老写法，仍受支持 |
| 渲染器名 | `settings.setRenderer(VulkanSystemDelegate.RENDERER_NAME)`（`"icyboxs.Vulkan"`） | 配合系统委托使用 |

`VulkanBackend` 供"调用方自己持有 SDL 窗口"的嵌入场景使用：
`createContext(settings)` / `createRuntime(settings, sdlWindow)` / `createRenderer(runtime)`。

**窗口宿主抽象**：后端与窗口之间的契约收敛在 `window/WindowHost`
（窗口句柄、像素尺寸、可渲染状态、标题、`VulkanRuntime`/`Renderer`）。
`VulkanContext` 目前仍继承 `LwjglWindow` 以复用其线程生命周期与 SDL 输入，
但**其余后端代码只依赖 `WindowHost`**；`WindowHostContractTest` 会断言该接口
不泄漏 `LwjglWindow` 类型，避免版本耦合从新接口漏回来。
后续若改为自实现 `JmeContext`，只要继续实现该接口即可。

**窗口创建失败的诊断信息**：`SDL_CreateWindow(..., SDL_WINDOW_VULKAN)` 失败时
`VulkanContext` 不再只转抛 `SDL_GetError()`，而是附带当前 SDL 视频驱动、
可用驱动列表与已生效的 `SDL_HINT_VULKAN_LIBRARY`。原因是 SDL 在拿不到桌面时会
**静默回落到 `offscreen` 驱动**，而该驱动加载 Vulkan 失败时报的正是
`Failed to load Vulkan Portability library`（macOS 措辞，但 Windows 上同样会
出现），单看错误文本会误判成“Vulkan 没装”。驱动名是 `offscreen`/`dummy` 时
异常里还会补一句“没有可用的桌面会话 / `SDL_VIDEO_DRIVER` 被设置”的提示。
成功路径上驱动名走 `FINE` 日志。macOS 的 MoltenVK 路径桥接见 §28.3。

### 34.2 属性开关表

| 属性 | 默认 | 作用 |
|---|---|---|
| `jme3.renderer=vulkan` | 未设置 | 选择本后端（也接受环境变量 `JME3_RENDERER`） |
| `jme3.vulkan.shaderAdapter` | `true` | 是否把标准 GLSL 适配成 Vulkan GLSL |
| `jme3.vulkan.pushConstants` | `false` | per-object uniform 走 push constant（§14.2b） |
| `jme3.vulkan.autoInstance` | `false` | Layer 3 实例 SSBO 合并（§37）；设备门失败时强制 false |
| `jme3.vulkan.debug.autoInstanceVerify` | `false` | 合并执行自检（仅调试） |
| `jme3.vulkan.validation` | `false` | 开启 `VK_LAYER_KHRONOS_validation` |
| `jme3.vulkan.requireValidation` | `false` | 校验层/`VK_EXT_debug_utils` 缺失时直接失败 |
| `jme3.vulkan.stats` | `false` | 退出时打印 `[stats]` 汇总（§34.5） |
| `jme3.vulkan.pipelineCache` | `true` | 是否把 `VkPipelineCache` 落盘（§34.4） |
| `jme3.vulkan.pipelineCacheDir` | 系统缓存目录 | 覆盖 blob 存放目录 |
| `jme3.vulkan.pipelineCacheMaxMb` | `32` | 单个 blob 的字节上限 |
| `jme3.vulkan.shaderCache` | `true` | 是否缓存 GLSL 适配结果与最终 SPIR-V（§30.3.1） |
| `jme3.vulkan.passFormatCheck` | `error` | 颜色/深度附件格式校验：`error` 抛异常（默认，§21.6）、`warn` 只告警、`off` 关闭 |
| `jme3.vulkan.debug.formats` | `false` | 为每个新 `PassKey` 打印颜色/深度格式 |
| `jme3.vulkan.debug.profiling` | `false` | 打印每帧 pass 数 / mesh 分布 / Layer 3 占比 |
| `jme3.vulkan.debug.pipelineCacheVerify` | `false` | 静态管线缓存命中时重建完整 key 并断言 |
| `jme3.vulkan.dumpUboLayout` | `false` | 打印每个 pipeline 的 union UBO 成员 |
| `jme3.vulkan.disableFastUboPack` | `false` | 退回旧 UBO 打包路径做 A/B |
| `jme3.vulkan.vulkanLibrary` | 未设置 | 覆盖交给 SDL 的 Vulkan loader 路径（`SDL_HINT_VULKAN_LIBRARY`，§28.3） |
| `jme3.vulkan.device` | 未设置 | 物理设备索引或名称子串（也接受 `JME3_VULKAN_DEVICE`） |
| `jme3.vulkan.present` | 未设置 | `fifo` / `mailbox` / `immediate`（§9.8.1） |
| `jme3.vulkan.swapchainImages` | 驱动 `minImageCount` | 覆盖交换链图像数（A/B） |
| `jme3.vulkan.demo.frames` | `0`（demo） | 第 N 帧后自动 `stop()`；`VulkanSmokeTest` 默认 30 |
| `jme3.vulkan.demo.validation` | `false` | demo 的校验层开关（等价 `setGraphicsDebug(true)`） |

读取入口统一在 `VulkanRuntimeOptions`，属性也可用同名环境变量（`.` → `_`、大写）。
布尔值接受 `false` / `0` / `off` / `no` 作为假值。

### 34.3 校验层行为（v3.10.0-beta3.0 起）

- 开启校验但层不可用 → **无条件 warning**（旧版本只在
  `VkDebugFlags.VK_CONTEXT_INIT_LOG` 下打印，等于静默）
- `requireValidation=true` → 直接抛 `IllegalStateException`，CI 不会带着
  未校验的路径通过

### 34.4 VkPipelineCache 落盘与清理规则

管线缓存由 `VkContext` 创建（设备创建后立刻执行，早于任何管线），
驱动 blob 的持久化交给 `VulkanPipelineCacheStore`：

```
VkPhysicalDeviceProperties.pipelineCacheUUID
  └─ VulkanPipelineCacheStore.open(vendorId, deviceId, uuid)
       ├─ load()   → 校验头部 → byte[] → vkCreatePipelineCache(pInitialData)
       └─ save(blob) ← vkGetPipelineCacheData()  ← 退出时（destroy）
```

清理规则（对应实现里的常量与分支）：

| 规则 | 实现 |
|---|---|
| 目录 | Windows `%LOCALAPPDATA%\jme3-vulkan`；Linux `$XDG_CACHE_HOME/jme3-vulkan` 或 `~/.cache/jme3-vulkan`；macOS `~/Library/Caches/jme3-vulkan`（可用 `jme3.vulkan.pipelineCacheDir` 覆盖，`VulkanCacheDirectory` 统一解析；着色器缓存放在其下的 `adapter/` 与 `spv/` 子目录） |
| 文件名 | `pipeline-v1-<vendorId>-<deviceId>-<pipelineCacheUUID>.bin` —— 换卡/换驱动天然是另一个文件 |
| 载入校验 | 头部 `headerSize >= 32`、`headerVersion == 1`、`vendorID`/`deviceID`/`pipelineCacheUUID` 与当前设备一致；任一不符 → 删除该文件并以冷启动继续 |
| 损坏回退 | 读取异常、`vkCreatePipelineCache` 返回非 `VK_SUCCESS`（如 `VK_ERROR_INCOMPATIBLE_DRIVER`）→ warning + 无缓存运行 |
| 写入方式 | 先写 `<file>.tmp-<pid>`，`force(true)` 后 `ATOMIC_MOVE` 覆盖；崩溃最多留下一个 tmp 文件 |
| 大小上限 | `jme3.vulkan.pipelineCacheMaxMb`（默认 32 MB）；超过则**丢弃并删除**旧 blob（blob 不能截断） |
| 保留数量 | 同一 `(vendorId, deviceId)` 只保留最新 2 个 UUID 的 blob，其余按修改时间删除 |
| 并发 | `<file>.lock` + `FileChannel.tryLock()`；拿不到锁的进程只读不写（`gpuSmoke` 会串行起多个 JVM，其他构建任务可能并行） |
| 关闭开关 | `jme3.vulkan.pipelineCache=false` |

**它只省驱动侧编译，不省我们的 GLSL 适配**：`VulkanShaderAdapter` 的
glslang（OpenGL 4.5）→ SPIRV-Cross → glslang（Vulkan 1.2）每一步都在本进程里跑，
不受 `VkPipelineCache` 影响。用 `-Djme3.vulkan.stats=true` 可以分别看到
`pipelines.createTime` 与 `shaders.compileTime` 两项——后者通常是冷启动的大头。

### 34.5 运行时统计

`-Djme3.vulkan.stats=true` 会在退出时打印：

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

计数器都在 `VulkanRuntimeStats` 里，累加点是 `VulkanPipelineManager`（管线）、
`VulkanShaders`（编译/SPIR-V 命中）、`ShaderAdapterDiskCache`（适配耗时/命中）、
`VulkanFrameDescriptors`/`VulkanMaterialDescriptors`（描述符集）、
`DrawExecutor`（draw call / 合并）、`VulkanDescriptors`（UBO 字节）、
`VulkanMeshManager`/`VkResourceFactory`（网格上传）、`VulkanDeferredReleaseQueue`（失败计数）；
`firstFrame` 由 `VulkanRuntime.renderFrame()` 在首帧后记录。

`gpuSmoke` 会 grep `[stats] dropped:` 行，任何非 0 计数都判失败。

---

## 35. 兼容矩阵

### 35.1 已验证（45 个 demo × 60 帧，校验层强制开启，0 报错）

| 领域 | 覆盖 |
|---|---|
| 标准应用 | **`SimpleApplication` 直接启动**（`VulkanHelloTest`，应用侧不写渲染代码；含默认 Stats/FlyCam AppState） |
| 上下文生命周期 | **重启后 Renderer 身份不变**（`VulkanContextRestartTest`）；**resize 时 renderArea 跟随真实 swapchain 尺寸**（`VulkanContextResizeTest`） |
| 标准材质 | Unshaded / Lighting / PBR / PBR+IBL / Sky / ShaderNodes |
| 渲染目标 | MRT、离屏 MSAA（resolve）、**主窗口 MSAA**、深度-only 阴影图、RTT、`copyFrameBuffer`/`readFrameBuffer` |
| 状态 | blend 全模式、depth、polygon offset、模板、线框/线宽、color write |
| 纹理 | 2D/Cube/3D/2DArray、mip 生成、BC/浮点/整数格式、阴影比较、各向异性、**DDS/DXT1**、**采样器数组**、**动态更新（原地重传 / 换 Image）** |
| 顶点 | 交错、归一化 Byte/Short/Int、Half/Double、实例化、**粒子四边形（每帧更新顶点+索引）**、**地形 LOD 索引整体替换** |
| 后处理 | **BloomFilter（多 pass offscreen）**、**WaterFilter（反射/折射 + 深度纹理）**、`FilterPostProcessor` |
| 延迟渲染 | **G-buffer MRT + 深度采样 + 全屏合成**（`VulkanDeferredTest`，见 §35.6） |
| 地形 | `TerrainQuad` 多 LOD + `Terrain.j3md` splatting（`VulkanTerrainTest`，断言 LOD 索引真的重传） |
| 离屏回读 | **离屏 viewport 渲染后立刻 `readFrameBuffer`**（`VulkanOffscreenReadbackTest`，每帧换色检测“读到上一帧”） |
| cube/array RT | **空 `TextureCubeMap` 6 面渲染 + 按 face 回读**（`VulkanCubeMapRtTest`，同一个 `FrameBuffer` 复用） |
| GPU 计时 | `VkQueryPool` timestamp（`GpuTaskProfiler`）：整帧 + **每个 profiler task** 的耗时；`VulkanPerStepGpuTimerTest` 断言重/轻步骤数值不同且有序 |
| 回归探针 | `VulkanMaterialCacheProbeTest`（材质缓存键回退即 exit 1）、`VulkanParityTest`（逐像素 checksum/compare） |
| 其它 | 应用 UBO、五阶段管线、SDL3 窗口/resize/DPI/全屏 |

### 35.2 受限

| 能力 | 现状 |
|---|---|
| 主窗口 MSAA | **已支持**（见 §35.5）：`AppSettings.setSamples(N)` 时 default pass 渲染到多重采样附件并 resolve 到交换链图像 |
| 计算着色器 | jME 3.10.0-beta3 的 `Shader.ShaderType` 无 `Compute`，只有低层 `VulkanRuntime` API |
| 采样器数组 | **已支持**（见 §35.4）：反射 `descriptorCount=N`，元素 0 绑定材质纹理，其余填白色占位纹理；jME 没有"逐个元素设置纹理"的 API |
| 浮点颜色附件 | `Caps.FloatColorBuffer*` 未声明（格式已映射，但 FBO 路径未验证） |
| 延迟渲染 | **机制已验证**（见 §35.6）：后端能力齐备，但引擎自带的 `GBuf.j3md`/`DeferredLightingFilter` 在 3.10.0-beta3 已不存在，需自备 filter 或 matdef |
| 地形 | **已支持**（见 §35.1）：`TerrainQuad` 多 LOD + `Terrain.j3md` splatting，`VulkanTerrainTest` 进 `gpuSmoke` |
| GPU 计时 | **已支持（per-task）**：`GpuTaskProfiler` 用 `VkQueryPool` timestamp，声明 `Caps.GpuTimerQuery`；`draw` 入队时带上当前 `taskId`，录制时在首/末个 draw 前后写时间戳，嵌套步骤自然重叠 |
| 点精灵 | **不受支持，但已给出明确诊断**（见 §35.2.1）：`POINT_SPRITE` + `gl_PointCoord` 组合会抛 `UnsupportedOperationException`，消息里带 shader 名与替代方案 |

### 35.2.1 点精灵（B3）

`Particle.j3md` 的 `PointSprite` 参数会注入 `#define POINT_SPRITE 1`，随后
`Particle.frag` 采样 `gl_PointCoord`。SPIR-V 没有这个内建，Vulkan 也没有
"点大小由 API 指定、片元里取点内坐标"这套语义。

处理方式：`ShaderSourceExtractor.checkPointSprites()` 在源码交给 glslang **之前**
检查"defines 内含 `POINT_SPRITE` 且源码含 `gl_PointCoord`"，命中即抛
`UnsupportedOperationException`，消息包含：

- 技术名（`Shader.ShaderSource.getName()`，例如 `ParticleSprite`）
- 原因（`gl_PointCoord` 无 SPIR-V 等价内建）
- 三条可行替代：`PointSprite=false` 的四边形/公告板粒子、`Glow` 技术（不采样
  `gl_PointCoord`），或改用 OpenGL 后端

只判定"define 真的存在"这一组合，因此普通粒子材质（`#ifdef POINT_SPRITE`
分支未激活）不受影响；`PointSpriteGuardTest` 覆盖了正反两个方向。

### 35.3 不支持

| 能力 | 原因 |
|---|---|
| `Canvas` / `OffscreenSurface` 上下文 | 只实现 `Display`（SDL 窗口句柄不是 HWND） |
| MSAA + cube/array 渲染目标 | MSAA 内部颜色/深度附件固定为 2D，`vkCmdResolveImage` 只写 layer 0；MSAA 仅用于 2D FBO |
| 主帧缓冲的“同步”回读 | `readFrameBuffer(null)` 仍读最近一次已提交的交换链图像；只有**全部是离屏目标**的待处理队列会在回读前强制提交（见 §21.5） |
| 多线程命令录制 / bindless | 未实现，也暂无计划 |

### 35.4 采样器数组（B2）

`uniform sampler2D m_Tex[4]` 的完整链路：

| 环节 | 实现 |
|---|---|
| 反射 | `SpirvStageParser` 用 `spvc_type_get_num_array_dimensions` / `spvc_type_get_array_dimension` 读出长度，写入 `DescriptorBinding.descriptorCount`（图像维度从 base type 读） |
| 布局 | `VkPipelineLayoutSignature.BindingSig` 带 `descriptorCount`（参与 layout 缓存键），`PipelineLayoutFactory` 用它填 `descriptorCount(N)` |
| 绑定计划 | `BindingPlanBuilder` → `BindingPlanEntry.descriptorCount` |
| 写入 | `PlanDrivenSetResolver` 对 `count > 1` 走 `VulkanDescriptors.writeSampledImageArray`（`dstArrayElement=0`、`descriptorCount=N`）：元素 0 = 材质纹理，元素 1..N-1 = 与视图类型匹配的白色纹理，保证整组描述符有效 |
| 验证 | `SamplerArrayReflectionTest`（4 个 CPU 用例，含适配器保留 `[4]` 与 signature 区分）+ `VulkanSamplerArrayTest`（GPU，`gpuSmoke` 清单内，校验层零报错） |

> 限制：jME 的 `MatParam` 只能持有一个 `Texture`，所以只有元素 0 能由材质设置；
> 其余元素固定为白色。若将来需要逐元素绑定，需要扩展 `DrawCmd` 的纹理槽位映射。

### 35.5 主窗口 MSAA（B1）

`AppSettings.setSamples(N)` 时，主窗口也走多重采样，而不是只有离屏 FBO 才有：

| 环节 | 实现 |
|---|---|
| 采样数决策 | `VulkanRuntimeLifecycle.resolveMainSamples()`：`min(settings.getSamples(), 设备上限, 8)`，向下取 2 的幂；`s.mainSampleCount` |
| 管线 | `refreshDefaultPassKey()` 把采样数写进 `PassKey.samples`（`VK_SAMPLE_COUNT_*`），管线随 `rasterizationSamples` 生效 |
| 附件 | `VulkanRuntimeFacade.getOrCreateMainMsaaColor/Depth()` 按 **frame slot** 缓存多重采样附件（交换链尺寸/采样数变化时重建），颜色格式取交换链格式、深度取 `depthFormat` |
| 渲染 | `DefaultFrameRecorder.beginPass` 在 `pass.target == null && samples > 1` 时把颜色/深度附件指向 MSAA 纹理 |
| resolve | `endPass` → `resolveToSwapchain`：MSAA 颜色 `COLOR_ATTACHMENT→TRANSFER_SRC`、交换链图像 `COLOR_ATTACHMENT→TRANSFER_DST`，`vkCmdResolveImage`，随后两者回到 `COLOR_ATTACHMENT`，`recordFrame` 再转 `PRESENT_SRC` |
| Caps | `VulkanCaps.populate(..., mainSampleCount)` 仅在 `> 1` 时声明 `Caps.Multisample` |
| 验证 | `VulkanCapsTest`（1 vs 4 的条件声明）+ `VulkanMainMsaaTest`（`setSamples(4)`，`gpuSmoke` 清单内，校验层零报错） |

无 MSAA 请求时（`samples <= 1`）走原路径：直接渲染到交换链图像，不发 resolve，
`Caps.Multisample` 不声明。深度附件不做 resolve（与离屏 MSAA 一致）。

### 35.6 延迟渲染（Deferred）

3.10.0-beta3 的现状：`Common/MatDefs/Light/Deferred.j3md`（头部写着 "Don't use this"）
和 `GBuf.vert/frag` 还在，但 **`GBuf.j3md` 缺失**，**`DeferredLightingFilter` 已被移除**，
stock API 无法驱动延迟管线。

`VulkanDeferredTest` 因此用测试专用 matdef 搭了一条等价管线，验证后端必须提供的四件事：

| 环节 | 实现 |
|---|---|
| G-buffer 写入 | `TestJ3md/DeferredGBuf.j3md`：`inPosition/inNormal/inTexCoord/inColor` → `outAlbedo`(loc 0) + `outNormal`(loc 1) 的 **MRT**；albedo 走顶点色，避免依赖额外 UBO |
| 深度 | `FrameBuffer.setDepthTexture(Depth24)`，pass 结束后由 `DefaultFrameRecorder` 转回 `SHADER_READ_ONLY` 供采样 |
| 合成 | `TestJ3md/DeferredShade.j3md`：GUI 正交相机 + 全屏 Quad，`set 1` 绑定 3 个 sampler（`AlbedoBuffer`/`NormalBuffer`/`DepthBuffer`），用 G-buffer 法线做方向光 `N·L`，深度做距离雾 |
| 顺序 | `createPreView` 渲染 G-buffer → `createPostView` 合成；两趟都经 `PassKey`/`DrawQueue.RenderPass` 切换目标 |

验证方式：`gpuSmoke` 中 `VulkanDeferredTest` 以 `frames=60 + validation` 运行，校验层零报错；
`-Djme3.vulkan.stats=true` 可见每帧约 4.4 次 draw（3 个 G-buffer 几何 + 1 次合成），
证明两趟都真的录进了命令缓冲。

> 这不是"引擎 deferred 可直接用"的证明——要恢复官方延迟管线，需要上游补回
> `GBuf.j3md` 与 `DeferredLightingFilter`，或由本仓库提供一个 filter 实现。

### 35.7 性能基线（阶段 4 · C）

三个典型场景，各 300 帧、`-Djme3.vulkan.stats=true`（RTX 3070 Ti，1280×720）：

| 场景 | pipelines (create/hits) | draws/帧 | descriptor sets/帧 | uboBytes/帧 | GPU 帧时间 |
|---|---|---|---|---|---|
| `VulkanStockPbrTest` | 3 / 4211 | 11.0 | 4.0 | 8.5 KB | ~0.05 ms |
| `VulkanFilterTest`（Bloom 等后处理） | 14 / 7812 | 17.1 | **16.1** | 8.7 KB | 0.53 ms |
| `VulkanShadowTest` | 3 / 1803 | 4.0 | 3.0 | 3.1 KB | 0.05 ms |
| `VulkanTerrainTest` | 1 / 1504 | 4.0 | 2.0 | 1.0 KB | 0.09 ms |

结论：

- **不需要额外的 UBO 分桶/排序优化**。opaque 队列已按 `(pipelineHash, materialHash)` 排序
  （`DrawQueue.precomputeAndSort`），每 draw 的 UBO 是逐帧 bump 分配的连续 slice；
  最高的 `VulkanFilterTest` 每帧 16 个描述符集，主要来自后处理 ping-pong 输入纹理
  （每趟的纹理组合都不同，缓存无法命中），而 GPU 帧时间只有 0.53 ms，描述符分配
  不在关键路径上。
- app-UBO 描述符缓存同样无收益（`VulkanUboTest` 前后均 602 sets / 301 draws）。
- 真正值得继续做的是**启动期**（着色器适配/编译），已在阶段 2 用两层磁盘缓存解决：
  热启动 `firstFrame` 1073 ms，其中后端侧只剩 ~480 ms 的设备/交换链初始化。

**阶段 5 补充（RTS 800 draw/帧场景）**：上面的 demo 每帧只有 4~17 个 draw，所以
per-draw 成本看不出来。RTS 实测（1920×1080、vsync off、800 draw/帧、GPU 只有 0.21 ms）
暴露了真正的瓶颈——**每 draw 的 CPU 提交**：

| 项 | 修复前 | 说明 |
|---|---|---|
| Vulkan autostart fps | 402（帧时间 2.45 ms） | GPU 仅 0.21 ms，90% 是 CPU |
| OpenGL 4.5 同场景 | 1222（0.82 ms） | 后端自身只占 7% Java 采样 |
| JFR `DrawCmdBuilder.build` | 39% inclusive | 静态缓存因 `mesh == cachedMesh` 永不命中 |
| `VkPipelineKey` 构造 + 哈希 | 11% | 每 draw 重建 key + 2 个 `int[16]` |
| pipeline 相关 HashMap 查找 | 6.8% | 5 次/ draw |

修复即 §6.5 的材质 / 管线变体两级缓存：`pipelineResolve` 命中率从 ~50% 提到
**100.00%**（整场 miss 仅 39 次冷启动），RTS autostart fps 402 → **560~640**，
帧时间 2.45 ms → 1.55~1.78 ms，GPU 帧时间仍只有 0.25~0.31 ms。

修复后剩余的 Java CPU 几乎都在 jME 核心（`TempVars.clear` 9%、
`Uniform.setValue` 的 `Matrix4f.equals` 7%、`TechniqueDef.getShaderParamDefineId`
与 `ListMap.get` 的 `String.hashCode` 8%、`Material.updateRenderState` 4%），
后端自身只剩 `meshLayoutSignature` 3.5% / `getOrCreateMeshGpu` 3.2% /
`packUboForDraw` 2.6%。也就是说**再往下压就得减少 draw 数**。

**阶段 6：空网格（BitmapText 未使用的 atlas page）**。RTS 的 `-Drts.debug.renderStats`
显示 HUD 每个 label 都是 **16 个 `BitmapTextPage`** 几何体（字体图集每页一个），
其中 15 个页没有字形、`vertexCount == 0`，但每帧仍各占一次完整提交。在
`VKRenderer.renderMesh` 里提前丢弃这类网格后：

| 项 | 优化前 | 优化后 |
|---|---|---|
| draw/帧 | 806（profiler 开）/ ~390（profiler 关） | **65** |
| Vulkan autostart fps | 650（profiler 关） | **1555** |

`DetailedProfilerState` 常开本身也要 0.4~0.6 ms/帧（GUI 几何体 384 → 797），因此
RTS 现在默认关闭它，用 `-Drts.debug.profiler=true` 或控制台 `/Profiler 1` 开启。

**阶段 7：帧收尾五段计时（0.0.10）**。`-Djme3.vulkan.stats=true` 现在会打印
`VulkanFrameDriver.renderOneFrame` 里 CPU 侧的五个阶段（整场平均）：

```
[stats] frame: n=36437, images=2, total=0.243 ms,
               wait=0.002, acquire=0.009, record=0.090, submit=0.024, present=0.117
```

RTS 自动开局（65 draw、GPU 0.12 ms、帧 0.45 ms）的结论：

| 阶段 | 耗时 | 结论 |
|---|---|---|
| `wait`（等帧 fence） | 0.002 ms | CPU 完全没被 GPU 拖住 |
| `acquire`（取图 + 等 fence） | 0.009 ms | 主机侧同步 acquire 的代价可以忽略 |
| `record`（录制 65 个 draw） | **0.090 ms** | 1.4 µs/draw，唯一还能靠改代码压缩的项 |
| `submit` | 0.024 ms | 正常 |
| `present` | **0.117 ms** | 占帧收尾一半 |

**`present` 与交换链深度无关**：把 `minImageCount` 从 2 提到 3（`images=2 → 3`）后
present 反而从 0.117 变成 0.134 ms，`wait` 仍然只有 0.002 ms。也就是说这 0.12 ms
是 Windows 窗口化 present 路径（驱动/DWM）的固定成本，不是"图像被合成器占着"。
所以**不要**再往"多帧 in flight / acquire 异步化"上投入——`wait+acquire` 合计
只有 11 µs，那条路的上限就在那里；能压的只有 `record`。


---

## 36. 文档与代码一致性

`.\gradlew docCheck` 会遍历 `src/main/java` 下所有类名，断言它们都出现在本文档中
（当前 **132** 个类；`com.jme3.util.vulkan.IOUtils` 是唯一豁免的内部工具）。
新增子系统时忘记写文档会让这个任务报红，避免文档再次腐化。

```powershell
.\gradlew docCheck            # 列出未写入文档的类
.\gradlew docCheck -PdocCheckVerbose=true
```

配合 `.\gradlew gpuSmoke` 使用：前者保证"文档提到的东西存在"，后者保证
"文档说能跑的东西真的能跑"。

---

## 37. Layer 3：per-object 实例数组合并（autoInstance，默认关）

opt-in（`-Djme3.vulkan.autoInstance=true`）。开启后 union 块由 normalizer 发射为
`layout(std140, set=0, binding=0) readonly buffer VkPerDrawInst { VkPerDrawInstData
vkInstData[]; }`，成员经 `#define name vkInstData[VkInstIdx].name` 寻址（宏必须排在
块声明之后），块尾 `_vkInstPad[N]`（std140 float[N]：对齐 16、步长 16）把 ArrayStride
抬到 CPU 侧 256B 切片。门控走 `#define VULKAN_INSTANCE_SSBO` 的 defines/源文本通道
（spike Q2 禁令：normalize() 只按自身输入文本分支，磁盘键 = 适配前文本 + 预算 + 变体
版本）。FS 的实例索引经 `flat int vkInstanceIndex` varying（VS 写 `gl_InstanceIndex`，
void-main 序言注入；FS 直读 builtin 被 glslang/VUID 判死，`gl_PrimitiveID` 捷径因耦合
可选 geometryShader 特性被否决——均由 `ShaderPipelineTest` 用例钉住）。含 TCS/TES/GS
的管线一律不注入。

**位等价论证（diff=0 的依据）**：实例槽是逐字节拷贝的同一批 float（每成员
`dc.uboData` 按变体布局打包，与逐 draw 通路同源同值）；着色器仍是"同一个 mat4 × 同
一个 vec4"，无新增/重排浮点运算 ⇒ 裁剪坐标逐位相同。**已否决**：Instancing.glsllib 的
`viewProj*(world*pos)` 重排（结合律不同 ⇒ 亚像素差）。实测证据：共享-Mesh 探针合并臂
与非合并臂像素校验和逐位相同（a98b323f06b8fd53，groups=183）；gpuSmoke 45/45 带验证层
与 `debug.autoInstanceVerify` 全过；parity 开/关各 diff=0。

**合并判定 = `AutoInstanceMergeRule`（纯 CPU、14 条谓词，单测全覆盖）**：不透明、
depthFunc∈{Less,LessOrEqual}、同 `pipelineKey`/`materialBatchKey`/`VkMeshGpu` 身份、
材质级区段逐字节相同（per-object 与 `_vkInstPad` 豁免）、viewport/scissor/depthRange/
polygonOffset/lineWidth/wireframe 一致、无应用级 UBO/SSBO/image、无 TCS/TES/GS、无
instanceData 且 `instanceCount==1`、无 POINT_SPRITE、`run≥3` 且 ≤ min(cap,
`INSTANCE_VIEW_BYTES`/stride)、同 `profileTaskId`、用户 VS 不引用
`gl_InstanceIndex/gl_InstanceID/gl_BaseInstance`（合并会改变其值）。sampler 集到 32
容量整组拒（C7b 键宽度教训）。

**执行**（`DrawExecutor` 合并分支，仅当 `SetBindingPlan.unionIsInstanceSsbo`）：
一次 `allocPerDrawRange` 连续预留 N 槽（失败 ⇒ 该组回退逐 draw，计 `rangeFallback`，
不进 dropped 闸），逐成员 `writePerDraw` 写 `base+k×stride`，一次 bind（动态偏移 =
base，描述符 {ring,0,1MiB} 跨 run 恒定 ⇒ frame-cache 键无需 buffer/range 维度），一次
`vkCmdDrawIndexed(ic, N)`；`profileBegin/End` 取 run 首/末成员。两条曾被验证层推翻的
假设（WHOLE_SIZE×dynamicOffset 互斥；可写 SSBO×VS/FS 读需可选 stores 特性 ⇒
`readonly`）。

**为什么默认关、且 Layer 3 作为帧时间项已关闭**（C13 + Q4b 终局，2026-11-29）：谓词 5 是
`VkMeshGpu` 身份，jME 的所有权模型是"每 Geometry 一个 Mesh"——unique-mesh 场景（最常见）
groups 恒 0，SSBO 变体只有开销（交替背靠背带内 A/B 实测 ≈**+14%**；早先单轮报的 +32% 是
跨臂 present 漂移失真，已按新协议重测修正）。更关键的是 shared 档实测：5000 draw 塌进
5 个 vkCmd（1000×，`mergeExec` 每轮复核）**帧中位 ≈0% 改善**——每-draw 成本大头在
build 段（前端遍历 + DrawCmd 构建 + 打包，6.4–6.9ms），执行层合并根本不触碰，record 段
省掉的只有发令 + 一次 bind。场景级预检只能免"税"、造不出已被证伪的"收益"，不立项；
per-material opt-in API 同理不建。功能保留 opt-in（对提交-bound 的平台/后端是已验好的
资产）；实例化若要兑现帧时间，唯一有效入口是**前端命令级批处理**（跳过逐 Geometry 的
`Material.render`/`build`），另立项另评审。数据与协议：交替背靠背带内 A/B（shared
档 1000→5000 draw 三档，env-anchor 校准）。

---

## 附录 A: 纹理格式映射表

jME3 `Image.Format` 到 Vulkan `VkFormat` 的映射关系（唯一实现点 `VkFormats`）：

| jME3 Format | Vulkan Format | 说明 |
|-------------|---------------|------|
| `RGBA8` | `VK_FORMAT_R8G8B8A8_UNORM`（sRGB：`_SRGB`） | 标准 32 位 RGBA |
| `RGB8` / `BGR8` / `ABGR8` / `ARGB8` | `VK_FORMAT_R8G8B8A8_UNORM` | 上传时重排/补齐为 RGBA8 |
| `BGRA8` | `VK_FORMAT_B8G8R8A8_UNORM` | 直接使用 |
| `RGBA16F` | `VK_FORMAT_R16G16B16A16_SFLOAT` | 半精度浮点 |
| `RGBA32F` | `VK_FORMAT_R32G32B32A32_SFLOAT` | 全精度浮点 |
| `RGB111110F` | `VK_FORMAT_B10G11R11_UFLOAT_PACK32` | 打包浮点 |
| `RGB9E5` | `VK_FORMAT_E5B9G9R9_UFLOAT_PACK32` | 共享指数 |
| `DXT1/3/5` | `VK_FORMAT_BC1/2/3_*_BLOCK` | 压缩，不可作渲染目标 |
| `RGTC1/2`、`BC6H`、`BC7` | `VK_FORMAT_BC4/5/6H/7_*` | 同上 |
| `Depth16` | `VK_FORMAT_D16_UNORM` | 16 位深度 |
| `Depth24` / `Depth24Stencil8` | `VK_FORMAT_D24_UNORM_S8_UINT` | 含模板位 |
| `Depth32F` | `VK_FORMAT_D32_SFLOAT` | 32 位浮点深度 |
| `Luminance8` | `VK_FORMAT_R8_UNORM` | 单通道灰度 |
| `Luminance8Alpha8` | `VK_FORMAT_R8G8_UNORM` | 双通道灰度+Alpha |

> 当 `linearizeSrgbImages = true` 时，8 位颜色纹理使用对应的 `_SRGB` 变体。

---

## 附录 B: 顶点属性 Location 映射表

**没有固定的 location 表**：location 由着色器自行声明，`VertexLayoutResolver` 从
SPIR-V 反射读出 `location + name + components`，再按名字映射到 jME3
`VertexBuffer.Type`（映射规则见 §12.7）。管线侧只按反射结果生成
`VkVertexInputAttributeDescription`，因此自定义着色器可以任意安排 location。

| 分量数 | VkFormat |
|--------|----------|
| 1 | `VK_FORMAT_R32_SFLOAT` |
| 2 | `VK_FORMAT_R32G32_SFLOAT` |
| 3 | `VK_FORMAT_R32G32B32_SFLOAT` |
| 4 | `VK_FORMAT_R32G32B32A32_SFLOAT` |

> 顶点数据在 `VertexDataConverter` 中统一转换为紧密 float32；`> vec4` 的属性
> （如 `mat4 inInstanceData`）会拆成连续多条 vec4 attribute description。
> mesh 未提供的属性使用 `stride = 0` 的常量绑定（默认 `(0,0,0,1)`），满足
> Vulkan “每个 shader input location 都必须有描述”的规则。

---

## 附录 C: 着色器变体系统

### C.1 VkVariantKey

`VkVariantKey` 控制着色器变体开关，影响 Shader Adapter 注入的 `#define` 宏：

```java
public final class VkVariantKey {
    public final boolean hasColorMap;   // 是否有颜色贴图
    public final boolean hasColor;      // 是否有顶点颜色
    public final boolean hasLightMap;   // 是否有光照贴图
}
```

### C.2 VkShaderKey

`VkShaderKey` 是着色器组合的唯一标识，包含着色器哈希和变体开关：

```java
public final class VkShaderKey {
    public final int vertHash;          // 顶点着色器 GLSL 哈希
    public final int tescHash;          // TCS（0 = 不存在）
    public final int teseHash;          // TES（0 = 不存在）
    public final int geomHash;          // GS（0 = 不存在）
    public final int fragHash;          // 片元着色器 GLSL 哈希
    public final VkVariantKey variant;  // 变体开关
}
```

### C.3 变体缓存策略

相同 `(vertHash, tescHash, teseHash, geomHash, fragHash, variant)` 组合的着色器只编译一次，
缓存到 `VulkanShaders.shaderCache` 中（键为 `(stage << 32) ^ glsl.hashCode()`）。

---

## 附录 D: 帧级描述符池增长策略

### D.1 VulkanFrameDescriptors

`VulkanFrameDescriptors` 管理每帧的描述符池，支持自动增长以应对突发需求：

```
初始化（每帧槽位一套；maxSetsPerFrame = 16384，maxSamplers = maxSets*8）:
  ├─ initialMaxSets = max(256, maxSets)
  ├─ initialMaxCombinedImageSamplers = max(512, maxCombinedImageSamplers)
  └─ 创建初始池

allocSet(targetSetLayout):
  ├─ 从 currentPoolIndex 开始尝试分配
  ├─ 当前池满 → currentPoolIndex++ → 尝试下一个池
  ├─ 所有池满 → growPools() → 创建新池（容量翻倍）
  └─ 从新池分配

beginFrame():
  ├─ 保留最近 MAX_POOL_RETAIN_COUNT (16) 个池
  ├─ 销毁超出保留数量的旧池
  ├─ 重置所有保留池 (vkResetDescriptorPool)
  └─ currentPoolIndex = 0
```

### D.2 描述符池类型配置

每个描述符池包含以下类型的描述符：

| 描述符类型 | 数量 | 说明 |
|-----------|------|------|
| `UNIFORM_BUFFER_DYNAMIC` | max(maxSets*4, 4096) | 动态 UBO |
| `COMBINED_IMAGE_SAMPLER` | max(maxCombinedImageSamplers, maxSets*8) | 纹理采样器 |
| `STORAGE_BUFFER` | max(maxSets, 512) | 存储缓冲 |
| `STORAGE_IMAGE` | max(maxSets, 512) | 存储图像 |
| `STORAGE_BUFFER_DYNAMIC` | max(maxSets*4, 4096) | autoInstance 实例 SSBO（§37） |

`maxSets` 下限钳制为 1024（`VkDescriptorPoolCreateInfo.maxSets`）。

---

## 附录 E: 关键接口说明

### VkCommandRecorder

```java
public interface VkCommandRecorder {
    void recordFrame(VkCommandBuffer cmd, int swapchainIndex,
                     int frameIndex, VulkanFrameInfo frame);
}
```

命令录制接口，由 `VKRenderer` 和 `DefaultFrameRecorder` 实现。

### VulkanFrameInfo

帧信息封装对象，包含：
- `vk`: VkContext 引用 (Vulkan 核心对象)
- `runtime`: VulkanRuntime 引用
- `swapchain`: VulkanSwapchain 引用
- `pipeline`: VulkanPipeline 引用 (图形管线)
- `descriptors`: VulkanDescriptors 引用 (Per-Draw UBO 管理)
- `width` / `height`: 当前帧缓冲尺寸
- `clearColor`: 清屏颜色

---

## 附录 F: 错误处理策略

| 场景 | 处理方式 |
|------|----------|
| Vulkan API 调用失败 | 抛出 RuntimeException，含错误码 |
| 着色器编译失败 | Shaderc 报错 → 日志 SEVERE |
| SPIR-V 反射失败 | 降级返回空结果 (fallback) |
| 交换链过期 | 返回 NEEDS_SWAPCHAIN_RECREATE → 重建 |
| 资源失效 | 通过 Runtime 的 invalidate 方法通知后端 |
| cleanup 重入 | AtomicBoolean 防重入保护 |

---

## 附录 G: VulkanFrameInfo 结构

`VulkanFrameInfo` 封装单帧渲染所需的所有上下文引用：

```java
public final class VulkanFrameInfo {
    public final VkContext vk;                    // Vulkan 核心对象
    public final VulkanRuntime runtime;           // 运行时总控
    public final VulkanSwapchain swapchain;       // 交换链
    public final VulkanPipeline pipeline;         // 图形管线
    public final VulkanDescriptors descriptors;   // Per-Draw UBO 管理器
    public final int width;                       // 帧缓冲宽度
    public final int height;                      // 帧缓冲高度
    public final ColorRGBA clearColor;            // 清屏颜色
}
```

该对象在每帧开始时由 `VulkanRuntimeFrameLoop` 构建，传递给 `VulkanFrameDriver.renderOneFrame()` 和 `VkCommandRecorder.recordFrame()`。

---

## 附录 H: 线程模型

### H.1 单线程渲染模型

Vulkan 后端采用 **单线程渲染** 模型，所有 Vulkan API 调用均在主线程执行：

```
[主线程]
  ├─ SDL 事件轮询 (pollSdlEvents)
  ├─ jME3 场景更新 (listener.update)
  ├─ Vulkan 渲染 (runtime.renderFrame)
  │   ├─ 帧同步等待 (WaitForFence)
  │   ├─ 命令录制 (recordFrame)
  │   ├─ 命令提交 (QueueSubmit)
  │   └─ 呈现 (QueuePresent)
  └─ 帧率同步 (FrameLimiter.sync)
```

### H.2 CPU-GPU 并行

虽然渲染命令在单线程录制和提交，但通过帧槽轮转实现 CPU-GPU 并行：

```
时间线:
  ──────────────────────────────────────────────→
  CPU:  [录制帧0] [录制帧1] [录制帧0] [录制帧1] ...
  GPU:           [执行帧0] [执行帧1] [执行帧0] ...
```

### H.3 同步点

| 同步点 | 机制 | 说明 |
|--------|------|------|
| CPU 等待帧槽位 | `vkWaitForFences(inFlightFence)` | 确保上一帧同槽位已完成 |
| CPU 等待图像获取 | `vkWaitForFences(acquireFence)` | `vkAcquireNextImageKHR` 的 host 同步等待 |
| CPU 等待图像复用 | `vkWaitForFences(imagesInFlight)` | 确保该图像上一帧已完成 |
| CPU ← GPU 呈现完成 | `renderFinishedSemaphore` | 提交时信号，Present 时等待 |
| GPU 时间戳采集 | 帧槽 fence 之后 | `readFrameTimestamps` 只读已提交过的 slot |
| 资源传输 | `vkWaitForFences(transferFence)` | 阻塞等待 Staging 传输完成 |
| 帧缓冲回读 | `vkDeviceWaitIdle` | 离屏-only 队列 flush 前强制同步 |

### H.4 线程安全标记

| 字段/操作 | 线程安全机制 | 说明 |
|-----------|------------|------|
| `reshapeRequested` | `AtomicBoolean` | 窗口尺寸变化标记（可从事件线程设置） |
| `cleaningUp` | `AtomicBoolean` | 清理防重入保护 |
| `mainFbSrgb` | `volatile` | sRGB 开关（运行时可动态切换） |
| `linearizeSrgbImages` | `volatile` | 纹理线性化开关 |
| `defaultAnisotropicFilter` | `volatile` | 各向异性过滤级别 |

---

## 附录 I: 性能优化要点

1. **管线缓存**: 相同状态的绘制复用 VkPipeline，避免重复编译
2. **着色器缓存**: 相同 GLSL 源码复用 VkShaderModule
3. **描述符缓存**: FrameSetCache 减少 DescriptorSet 分配和写入
4. **材质描述符缓存**: VulkanMaterialManager 按材质哈希缓存描述符集
5. **绘制排序**: 不透明物体按材质排序，减少状态切换
6. **VMA 池化**: 内存块池化分配，减少 vkAllocateMemory 调用
7. **持久映射**: UBO 使用 VMA 持久映射指针，避免反复 map/unmap
8. **帧槽轮转**: CPU-GPU 并行，避免 CPU 等待 GPU
9. **延迟释放**: 批量释放资源，减少销毁开销
10. **Dynamic Rendering**: 无需 RenderPass 对象，减少 API 调用
11. **批量传输**: `beginTransferBatch()` 合并多次纹理上传为单次提交
12. **描述符池增长**: VulkanFrameDescriptors 自动扩容，避免频繁重建
13. **SPIR-V 反射缓存**: VkReflectionManager 缓存反射结果，避免重复解析
14. **高频变量 O(1) 访问**: VkUboLayout 缓存 g_Resolution/g_Time 偏移量
15. **帧级统计重置**: VulkanRuntimeStats.beginFrame() 重置瞬时计数器
16. **状态缓存优化**: ViewportScissorState 和 DrawExecutor 内部缓存上次绑定状态
17. **稀疏绑定窗口拆分**: SparseSetBinder 按连续 Set 编号拆分为多个窗口后逐个绑定
18. **空网格跳过**: `VKRenderer.renderMesh` 在构建 `DrawCmd` 之前丢弃 `vertexCount == 0` 的网格（`BitmapText` 未使用的 atlas page），RTS 实测把 806 draw/帧降到 65
19. **材质 / 管线变体两级缓存**: `DrawCmdBuilder` 按四维材质键缓存材质解析结果，按值签名缓存已解析的 pipeline / uboLayout / bindingPlan（§6.5）
20. **两层磁盘缓存**: 适配结果 + 最终 SPIR-V 落盘，冷启动 init→首帧 −54%（§30.3.1）
21. **VkPipelineCache 落盘**: 驱动侧管线缓存复用，换卡/换驱动自动失效（§34.4）
22. **动态网格环形槽**: `updateData` / 整体替换 buffer 都只做 memCopy，稳态无 VMA 创建（§15.5）
23. **每 draw 快路径**: 绑定结果身份复用 + `UboPackPlan`，1000 draw 帧时间 −30%（§14.2c）
24. **union UBO 裁剪**: 未引用成员剔除，Unshaded per-draw 切片 512B → 256B（§14.2d）
25. **主窗口 MSAA 附件按帧槽缓存**: 只在尺寸/采样数变化时重建（§35.5）

---

## 附录 J: 视口与裁剪矩形状态管理 (ViewportScissorState)

`ViewportScissorState` 是从 `DrawExecutor` 中抽取的独立组件，负责视口和裁剪矩形的状态缓存与坐标转换。

### J.1 状态缓存

维护上一帧的视口/裁剪矩形状态，仅在状态发生变化时发出 Vulkan 命令：

| 缓存字段 | 类型 | 说明 |
|----------|------|------|
| `lastVpX/Y/W/H` | `int` | 上次视口位置和尺寸 |
| `lastDepthStart/End` | `float` | 上次深度范围 |
| `lastScX/Y/W/H` | `int` | 上次裁剪矩形位置和尺寸 |

### J.2 视口应用 (applyViewport)

```
applyViewport(cmd, frameStack, dc, fbW, fbH):
  ├─ 比较 dc.vp* 与缓存 → 相同则跳过 vkCmdSetViewport()
  ├─ 边界裁剪到帧缓冲尺寸范围内
  ├─ Y 轴翻转: y = fbH - vy, height = -vh (Vulkan 视口原点在左下角)
  └─ vkCmdSetViewport(cmd, 0, vp)
```

### J.3 裁剪矩形应用 (applyScissor)

```
applyScissor(cmd, frameStack, dc, fbW, fbH):
  ├─ clipEnabled=true → 使用 dc.clipX/Y/W/H, Y 轴翻转
  ├─ clipEnabled=false → 跟随视口区域
  ├─ 比较与缓存 → 相同则跳过 vkCmdSetScissor()
  └─ vkCmdSetScissor(cmd, 0, sc)
```

### J.4 帧重置

每帧开始时调用 `reset()`，将所有缓存值设为 `Integer.MIN_VALUE` / `Float.NaN`，
强制下一帧重新发出视口和裁剪矩形命令。

---

## 附录 K: 稀疏描述符集绑定器 (SparseSetBinder)

`SparseSetBinder` 处理 Vulkan 中非连续的描述符集绑定场景。

### K.1 问题背景

Vulkan 的 `vkCmdBindDescriptorSets` 要求绑定的 set 编号连续。当 `DescriptorBindResult`
包含非连续的 set 索引时（如 set 0, 1, 3），需要拆分为多个连续窗口。

### K.2 窗口拆分算法

```
bindSparseDescriptorSets(cmd, stack, pipelineLayout, bindRes, ...):
  ├─ 若 setIndices 为空 (连续绑定):
  │   └─ 一次性 vkCmdBindDescriptorSets(cmd, bindPoint, pipelineLayout, firstSet, sets, dynOffsets)
  │
  └─ 若 setIndices 非空 (稀疏绑定):
      ├─ 按连续 set 编号拆分为窗口
      │   e.g. indices [0,1,3,4,5,7] → win0:[0,1] win1:[3,4,5] win2:[7]
      ├─ 为每个窗口分配对应数量的动态偏移量
      └─ 逐窗口调用 vkCmdBindDescriptorSets
```

### K.3 动态偏移量分配

```
buildDynamicCountBySet(bindRes, pipelineSetCount):
  ├─ 遍历 dynamicOffsetSetIndices
  └─ 为每个 set 计数: dynCountBySet[setIndex]++
```

`SparseSetBinder` 维护一个 `dynCursor` 指针，按窗口顺序从 `bindRes.dynamicOffsets` 中切分对应的动态偏移量子数组。

---

## 附录 L: 管线布局工厂 (PipelineLayoutFactory)

`PipelineLayoutFactory` 从 `VulkanPipelineManager` 中抽取，负责创建和缓存
`VkDescriptorSetLayout` 与 `VkPipelineLayout`。

### L.1 描述符集布局创建

```
getOrCreateDescriptorSetLayout(setIndex, bindings):
  ├─ 按 SetLayoutSignature (bindings 列表) 查缓存
  ├─ 未命中:
  │   ├─ 构建 VkDescriptorSetLayoutBinding[]:
  │   │   ├─ binding / descriptorType / descriptorCount=1 / stageFlags
  │   │   └─ 通过 parseDescriptorType() 将字符串映射为 VkDescriptorType 枚举
  │   ├─ vkCreateDescriptorSetLayout()
  │   └─ 存入 descriptorSetLayoutCache
  └─ 返回 cached/新建的 layout handle
```

### L.2 管线布局创建

```
createPipelineLayoutWithPushConstants(sig, setLayouts[]):
  ├─ 构建 VkPipelineLayoutCreateInfo
  ├─ 若 sig.pushConstants 非空:
  │   └─ 构建 VkPushConstantRange[]: offset/size/stageFlags
  └─ vkCreatePipelineLayout() → 返回 handle
```

### L.3 缓存键设计

**SetLayoutSignature**: 由 `List<BindingSig>` 组成，通过 `equals/hashCode` 去重。
相同绑定组合的 set 共享同一个 `VkDescriptorSetLayout`。

**VkPipelineLayoutSignature**: 由所有 set 的绑定信息 + push constant 范围组成，
缓存到 `Map<VkPipelineLayoutSignature, Long>`。

### L.4 销毁

```
destroy():
  ├─ 销毁所有缓存的 VkPipelineLayout (通过 HashSet 去重)
  ├─ layoutCache.clear()
  ├─ 销毁所有缓存的 VkDescriptorSetLayout
  └─ descriptorSetLayoutCache.clear()
```

---

## 附录 M: 绑定计划构建器 (BindingPlanBuilder)

`BindingPlanBuilder` 从 `VulkanPipelineManager` 中抽取，根据 SPIR-V 反射结果构建两个绑定计划。

### M.1 ParamBindingPlan 构建

```
buildParamBindingPlan(VkReflectionResult rr):
  ├─ 遍历 descriptorBindings:
  │   ├─ COMBINED_IMAGE_SAMPLER:
  │   │   ├─ 记录 setTextureSlot(set, slot) (最小 binding 优先)
  │   │   └─ 归一化名称 → samplerByName mapping
  │   └─ UNIFORM_BUFFER:
  │       └─ 记录 setUboSlot(set, slot) (最小 binding 优先)
  └─ 返回 ParamBindingPlan
```

### M.2 PipelineDescriptorBindingPlan 构建

```
buildPipelineBindingPlan(VkReflectionResult rr):
  ├─ 按 set 分组 BindingPlanEntry（DescriptorKind.of(type) 一次解析）
  ├─ 按 binding 升序排列
  ├─ 为每个 set 判定 CacheClass (MATERIAL > PER_FRAME > NONE)
  └─ 收集所有 dynamic 绑定 → dynamicOrder
```

### M.3 缓存级别判定

`chooseCacheClass(entries)`：

| 优先级 | 条件 | CacheClass |
|--------|------|------------|
| 1 (最高) | 含 `DescriptorKind.SAMPLER` | MATERIAL |
| 2 | 含 dynamic / UBO / STORAGE_BUFFER / STORAGE_IMAGE | PER_FRAME |
| 3 | 空 Set / 其他 | NONE |

`PER_DRAW` 枚举位保留但当前不会被 `chooseCacheClass` 产出。

---

## 附录 N: 计划驱动集解析器 (PlanDrivenSetResolver)

### N.1 架构

`PlanDrivenSetResolver` 是描述符绑定系统的核心执行器，负责按绑定计划解析纹理/UBO/SSBO并写入描述符集。

**按帧隔离的缓存设计**:

```
PlanDrivenSetResolver
  ├─ materialCacheByFrame: Map<Integer, Map<MaterialSetKey, Long>>
  │   └─ 每个帧槽位 (0/1) 独立的材质缓存 Map
  └─ frameCache: Map<Integer, Map<FrameSetKey, Long>>
      └─ 每个帧槽位独立的帧级缓存 Map
```

**帧开始时 (beginFrame)**:
1. 清空当前帧的旧句柄（底层 Pool 被 vkResetDescriptorPool 清空）
2. 清理历史冗余键（保留当前帧和上一帧，防止 `MAX_FRAMES_IN_FLIGHT` 变化时内存泄漏）

### N.2 写入操作

```
resolveAndWriteSet(req, setPlan, setLayout):
  ├─ CacheClass.MATERIAL → 查 materialCacheByFrame[frameIndex]
  │   └─ 命中 → 直接返回 set handle
  └─ CacheClass.PER_FRAME → 查 frameCache[frameIndex]
      └─ 命中 → 直接返回 set handle

allocAndWrite(req, setPlan, setLayout):
  ├─ allocDescriptorSetByLayout(frameIndex, setLayout)
  └─ 按 BindingPlanEntry 写入描述符:
      ├─ COMBINED_IMAGE_SAMPLER → writeSamplerBinding()
      │   ├─ pickTexture(req, setIndex, binding) 选取纹理
      │   └─ runtime.writeSingleImageToSet(set, binding, vkTex, sampler)
      ├─ UNIFORM_BUFFER → writeBufferBinding()
      │   └─ runtime.writeSingleBufferToSet(set, binding, handle, offset, range, dynamic)
      ├─ STORAGE_BUFFER → writeStorageBufferBinding()
      └─ STORAGE_IMAGE → writeStorageImageBinding()
```

### N.3 纹理选择 (pickTexture)

```
pickTexture(req, setIndex, bindingIndex):
  ├─ 遍历 DrawCmd.customImageTextures[]:
  │   └─ 匹配 (set, binding) → 返回对应 Texture
  └─ 若 !useWhiteTex0 → 返回 jmeTex0Snapshot
      └─ 否则 → 返回 null (触发 fallback 白色纹理)
```

### N.4 缓存键

**MaterialSetKey**: `{ setLayout, pipelineHash, views[], samplers[] }`
基于纹理视图和采样器组合去重，相同材质配置命中缓存。

**FrameSetKey**: `{ frameIndex, setLayout, pipelineHash, objectId, extraTexId }`
若 Set 仅含动态 UBO (无 SSBO/STORAGE_IMAGE)，则 `objectId=0, extraTexId=0` 实现全局共享。

---
