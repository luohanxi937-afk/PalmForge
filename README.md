# PalmForge（掌上工坊）

PalmForge 是一个面向 Android 的本地 AI 编程代理界面。它把 Codex CLI 的 agent 能力、Termux 的 Linux 运行环境和适合触屏的任务 UI 组合到一个独立 APK 中。

> 当前版本为 0.3.0-alpha.6，仅支持 ARM64，适合测试和共同开发。PalmForge 不是 OpenAI 或 Termux 的官方产品，也不隶属于这两个项目。

![PalmForge 主界面](docs/images/palmforge-home.png)

## 能做什么

- 在手机上创建、恢复和切换独立任务，保留历史会话。
- 搜索和分页浏览任务，并支持重命名、归档、恢复及创建完整任务分支。
- 使用可视化界面选择文件、权限等级、执行/规划模式、模型和推理强度。
- 在任务运行中追加引导、停止任务，并查看持续时间和工作状态。
- 让多个任务并行留在后台运行，并在完成、等待授权或等待回答时发送系统通知。
- 在规划模式中回答 Agent 主动提出的单选或自由输入问题。
- 默认收起命令、工具调用和长思考内容，减少对话滚动距离。
- 使用 Markdown 显示 Agent 的最终回复，并对第三方 API 错误做凭据脱敏。
- 按任务持久显示生成文件卡，支持打开、分享和保存到下载目录。
- 首次启动后自动准备 Python、Git 和 ripgrep，让 agent 可以实际操作本地工作区。
- 连接用户自己的 OpenAI Responses API 兼容服务，不在 APK 中预置密钥。

## 快速开始

1. 从项目 Release 下载 ARM64 APK 并安装。
2. 首次打开后等待基础运行环境初始化；开发工具会继续在后台安装。
3. 打开右上角“API 配置”，填写 Base URL、模型 ID、鉴权方式和密钥。
4. 新建任务，选择合适的权限等级后发送要求。

详细说明见 [用户指南](docs/USER_GUIDE.md)。

## 兼容性

- Android 7.0 或更高版本。
- ARM64-v8a 设备。
- API 服务必须兼容 OpenAI Responses API；仅兼容 Chat Completions 的接口不能直接使用。
- 第三方 API 的模型名称、推理参数和流式行为可能不同，兼容性由服务提供方决定。
- 首次安装 Python、Git 和 ripgrep 约需下载 116 MB，安装后额外占用约 682 MB；不同镜像和版本会有变化。
- 当前继承 Termux 的 targetSdk 28，仅面向 GitHub 侧载测试，不满足 Google Play 的最新上架要求。

## 安全说明

PalmForge 能在本机执行命令并读写文件。“完全访问 + 自动执行”相当于把工作区控制权交给模型，只应在可信任务和可信 API 服务上使用。

API 密钥由 Android Keystore 加密保存，不会编译进 APK，也不会经过 PalmForge 项目运营的中转服务器。运行时 Codex 只连接本机临时凭据代理，真实密钥不会进入 Codex、工具 Shell 或 MCP 子进程。Root、恶意系统组件或被篡改的安装包仍可能读取密钥。不要在 Issue、截图或日志中提交密钥。

更多内容见 [安全策略](SECURITY.md) 和 [隐私说明](PRIVACY.md)。

## 从源码构建

构建过程会下载固定版本并校验 SHA-256 的 Termux bootstrap 和 Codex Termux CLI，然后生成未纳入 Git 的 ARM64 运行时。

Windows:

~~~powershell
python scripts/prepare_bootstrap.py
.\gradlew.bat :app:assembleDebug
~~~

Linux/macOS:

~~~bash
python3 scripts/prepare_bootstrap.py
./gradlew :app:assembleDebug
~~~

完整环境、离线构建和发布签名说明见 [构建指南](docs/BUILDING.md) 与 [发布指南](docs/RELEASING.md)。

## 项目结构

- app：Android 应用、移动任务 UI 和 Codex app-server 客户端。
- terminal-emulator、terminal-view、termux-shared：从 Termux 继承并适配的运行环境代码。
- runtime：可复现运行时锁文件与 PalmForge overlay。
- scripts：bootstrap 构建、仓库审计和运行时冒烟测试。
- docs：架构、用户、构建和发布文档。

架构说明见 [ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 开源与上游

PalmForge Android 应用是 Termux app 的派生作品，整体按 GPL-3.0-only 发布。随运行时分发的 Codex CLI 来自 Codex Termux，按 Apache-2.0 发布并保留 OpenAI 与移植维护者的 NOTICE。

主要上游：

- [Termux app](https://github.com/termux/termux-app)
- [Termux packages](https://github.com/termux/termux-packages)
- [OpenAI Codex](https://github.com/openai/codex)
- [Codex Termux](https://github.com/DioNanos/codex-termux)

许可证与归属详见 [LICENSE.md](LICENSE.md)、[NOTICE](NOTICE) 和 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 贡献

欢迎提交可复现的问题、兼容性报告和聚焦的 Pull Request。提交前请运行：

~~~bash
python scripts/check_repository.py
./gradlew test
./gradlew :app:assembleDebug
~~~

具体要求见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 名称声明

“OpenAI”“Codex”“Termux”及相关名称和标识归各自权利人所有。本项目仅以必要方式说明兼容关系和来源，不授予任何商标许可。
