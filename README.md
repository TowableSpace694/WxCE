# WxCE

Wear OS / Android 手表端轻量微信客户端源码。

## 构建

本仓库仅包含源码，不包含闭源内核与提取资源。编译前需自行准备：

- `libs/wechat_alita_clean.jar`
- `app/src/main/jniLibs/`
- `app/src/main/assets/`

```bash
./build.sh assembleRelease
```
