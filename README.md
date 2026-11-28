# SaltKTV 欢唱舞台 — Salt Player for Windows KTV 插件 (v1.2.3)

基于 [`Moriafly/spw-workshop-api`](https://github.com/Moriafly/spw-workshop-api) (`0.1.0-dev23`) 开发的 Salt Player for Windows 桌面端 KTV 插件（适配 SPW 1.19.0 ~ 1.19.3+）。

## 核心功能

1. **原客户端左侧栏原生入口（点击弹出独立 KTV 舞台窗口）**
   - 通过 JDK 25 `ClassFile` 结构化字节码发现，在 Salt Player 原生左侧导航栏（“音乐库”下方）嵌入 **「KTV 欢唱」** 原生条目；不改动 SPW 主界面、底部迷你播放器或导航栈，彻底杜绝遮挡与按键异常。
   - **进入 KTV 自动联动**：点击「KTV 欢唱」或按 `Ctrl + Alt + K` 立即弹出独立 KTV 舞台窗口（支持 `F11` 全屏），自动暂停 SPW 原播放并同步 SPW 当前播放器音量到 KTV 主音量；关闭舞台窗口自动暂停 KTV 播放。
2. **内置 AI 人声/伴奏分离模型（`UVR-MDX-NET-Inst_HQ_3.onnx`）与温和 CPU 调度**
   - 插件内直接集成裁剪后的 Windows x64 **ONNX Runtime 1.22.0** 与 **`UVR-MDX-NET-Inst_HQ_3.onnx`**（无需额外安装 Python 或下载模型，导入即用）。
   - 限制 ONNX Runtime 推理线程数（2~4 核）并关闭自旋等待、降低后台调度优先级与分段礼让休眠，避免分离时吃满 CPU 占用。
   - 提供 **「AI 后台自动预分离」总开关**：开启后按 **「当前曲目 → 已点歌单第 1 首 → 第 2 首 …」** 顺序自动后台分离并缓存，顶歌/插播时动态重排，切歌直接秒加载；关闭后仅在切伴奏/导唱时按需分离。
   - 仍支持自动匹配同目录伴奏文件（`歌名 (伴奏)` / `_inst` / `Off Vocal` 等）。
3. **独立混音推子 / 输出设备热切换 / 实时升降调**
   - 舞台主控台内置可拖拽推子，独立调节 **主音量 (0%~150%)**、**伴奏音量 (0%~150%)**、**人声音量 (0%~150%)** 及 **麦克风耳返音量 (0%~100%)**。
   - **音效 / 设置** 中精简为不重复的高级设定：AI 预分离开关、快速预设、输出设备热切换、实时升降调（`-6`~`+6` 半音）、歌词时间微调、麦克风开关/拾音增益与录音人声对齐微调。
4. **KTV 经典双行逐字歌词大屏与商业化五线音准轨**
   - 原生支持 SPW 逐字歌词 `LyricsLine.Cell` 以及本地 `.ttml` / `.elrc` / `.spl` / `.lrc` / `.qrc` 与内嵌标签歌词；顶部 **「译文:开/关」** 控制外语翻译与注音显示，无翻译曲目会清晰提示 **「译文(无)」**。
   - 商业化 KTV 音准轨：5 线音阶网格 + 居中自适应音高窗 + 平滑连续胶囊旋律条（命中变金高亮）+ 发光演唱轨迹曲线 + 实时激光光标游标；参考音高基于 `orig - inst` 纯人声轨与歌词唱词窗提取，避免伴奏乐器干扰。
5. **本地曲库按歌手排序完整点歌台 & 动效反馈**
   - 点歌台默认按 **歌手名（中文拼音/字母）→ 歌名** 分组排序，并展示 **完整曲库列表**（不截断前 200 首），支持歌名 / 歌手 / 专辑 / **拼音首字母**（如 `zjl`、`qhc`、`cyx`）毫秒检索。
6. **CoreAudio 共享 WASAPI 耳返、硬件时钟对齐录音试听（支持拖动进度）& 扫码点歌**
   - 采集端优先 `basswasapi.dll` 硬件最小周期（低至 `3 ms`），耳返监听端采用直连 Windows CoreAudio COM `IAudioClient` 共享事件驱动输出（与 BASS 播放流 100% 无冲突，绝不暂停或阻断播放），缩短舞台播放缓冲至 `100 ms`，并在录音混音器中按硬件播放帧动态补偿对齐伴奏与人声。
   - 演唱结束可在成绩单中 **点击/拖拽进度条调整试听时间**，一键 **▶ 试听刚才的录音** 或 **💾 保存为 `.wav` 文件**。
   - 内置纯 Socket HTTP 服务与二维码，手机浏览器同一 Wi-Fi 下即可搜歌、点歌、顶歌、切歌、调音。

## 权限声明

- `library-read`：读取本地曲库目录、歌曲元数据、收藏状态与专辑封面。
- `key-bindings`：注册应用内与全局快捷键（`Ctrl+Alt+K` / `Ctrl+Alt+V` / `Ctrl+Alt+PageUp/PageDown` / `Ctrl+Alt+Right`）。
- `class-transform`：用于在原客户端左侧栏嵌入「KTV 欢唱」快捷入口（若未授予该权限，仍可通过 `Ctrl+Alt+K` 或插件配置打开独立 KTV 窗口）。

## 安装与构建

- 开源仓库：[https://github.com/YYGKD/salt-ktv-spw](https://github.com/YYGKD/salt-ktv-spw)

1. 在 SPW 中打开 **创意工坊 → 模组管理 → 导入模组**，选择 `build/libs/plugin-com.saltktv.spw.ktv-1.2.3.spmod`（或从 Steam 创意工坊 / GitHub Releases 获取）。
2. 启用插件并授权所需权限（升级更新后若新增了 `class-transform` 权限，请在弹窗中勾选确认后启用）。
3. 构建命令（通过本地代理拉取依赖与内置模型，或去掉代理参数直接构建）：

```powershell
.\gradlew.bat clean check plugin `
  -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=6666 `
  -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=6666
```

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。
