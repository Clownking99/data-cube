# A2.4 早期失败 HTML 原件与展示副本

四份旧 Gradle HTML 报告的原始字节（含生成器的尾空格）保存在 `agent-a24-legacy-html.raw.zip`，对应完整 SHA 和 bytes 见 `agent-a24-legacy-html.manifest.json`。归档逐条解压比对相同，先归档核验再调整展示文件。原始 XML、既有 build 证据和历史失败结论未修改。

同目录以下 `.html` 是便于 Git 审阅的展示副本，仅清除生成器尾空格，不能替代 ZIP 中的原始字节证据：

- agent-a24-p2-scope-targeted-first-failure.html
- agent-a24-p2-windows-temp-env-failure.html
- agent-a24-p3-product-first-failure.html
- agent-a24-p3-windows-temp-env-failure.html

首次 `git diff --cached --check` 因上述 HTML 尾空格失败；未修改 Git 全局或仓库 whitespace 配置。随后默认检查应以重新暂存后的实际结果为准，不能把首次失败抹去。
