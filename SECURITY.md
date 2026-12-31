# 安全报告

如果不可信的服务器、客户端、动画或资源可能导致越权操作、信息泄露、任意文件读写或远程拒绝服务，请私下报告。不涉及安全边界的安装、绘制和兼容问题见[获取帮助](SUPPORT.md)。

## 如何联系维护者

1. 打开本仓库的 [Security 页面](https://github.com/NekoWs/ParticleDrawing/security)。如果页面提供 **Report a vulnerability**，请通过该入口私下提交。
2. 如果没有这个入口，可在[本仓库新建空白 Issue](https://github.com/NekoWs/ParticleDrawing/issues/new) **只请求联络方式**，例如「请维护者提供安全问题的私密报告渠道」。Issue 是公开的，标题、正文和附件都不要包含受影响组件、触发条件、日志或样本。
3. 等仓库所有者 [NekoWs](https://github.com/NekoWs) 确认私密渠道后，再发送细节。不要把材料交给身份不明的回复者，也不要用公开 PR、网盘分享链接或未列出的 Gist 代替私密报告。

## 私下提供哪些信息

- ParticleDrawing 来源和版本、Minecraft、加载器、Java，以及受影响的是客户端还是服务端。旧版问题也可报告；如已知，请注明是否影响[最新稳定版](https://github.com/NekoWs/ParticleDrawing/releases)。
- 谁能触发、需要哪些权限或交互、预期限制和实际影响。
- 在自有或获授权的隔离环境中观察到的最小复现步骤、脱敏日志和可行的临时缓解办法。不要附真实凭据、他人数据或完整存档。

请与维护者协调修复和披露时间，再公开技术细节。`.pdrawc` 文件内置验签公钥，[验签只能检查完整性](doc/known-issues.md#只做完整性校验的签名)，不能证明作者身份。不要在生产服务器上试播可疑文件。
