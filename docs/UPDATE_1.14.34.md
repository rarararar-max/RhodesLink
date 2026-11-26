# 1.14.34 / versionCode 81

- 修复旧心跳状态超过 30 分钟后动画停止；前后台切换由生命周期恢复帧循环。保留状态原始时间和等级。
- 修复自动识图在聊天入口依赖 DeepSeek 设置页聊天测试标记，导致已适配型号被误判为未配置。私聊相册、拍照和群聊共用修复；提示区分配置缺失与未适配型号。
- 保留原有独立识图配置，ASR 验证规则不变。

构建：通用签名 Release；测试 HeartbeatTest、ModelConfigurationCompatibilityTest、VisionEndpointTest、DeepSeekAsrTest。33 项通过。版本号由 80 / 1.14.33 升至 81 / 1.14.34；沿用原 applicationId 和签名配置。未向用户设备安装。
