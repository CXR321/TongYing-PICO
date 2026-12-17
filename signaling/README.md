# 同映房间码

默认客户端使用 https://tongying-duo.pages.dev/v1 。若要自行部署，可使用自己的 Cloudflare Worker 和 D1。在此目录登录 Wrangler，创建 D1 数据库，将 wrangler.example.toml 复制为 wrangler.toml，填写自己的 database_name 和 database_id，再运行 `npx wrangler@4 deploy`。表由首次有效请求创建。访问部署地址的 /health 应返回 tongying-v1。

将 android 下 ShortRoom.kt 和 tools 下 verify-v5.mjs 中的接口地址换为自己的 /v1 地址，删除 ShortRoom.kt 中原域名对应的 DNS 备用逻辑。两端需要使用同一服务。不要提交账户配置或管理令牌。

生成 8 位随机数字，客户端派生 AES-GCM 密钥，按用途认证邀请和应答，以密钥的 SHA-256 摘要查找房间。房主另持随机的管理凭证。3 分钟过期，应答只能提交一次，房主收到应答或取消后请求删除。过期数据在下次创建时清理。数字码熵有限，持有数据库的人可能离线穷举。不要公开分享。每个来源 IP 每分钟分别限制创建、取邀请、应答各 24 次。

头显侧优先使用系统 DNS。若热点缓存无记录，OkHttp 也会尝试部署时解析的两个 Pages 地址，保留 TLS 域名校验。域名迁移时也要复查 ShortRoom.kt。服务不提供 TURN 中继，媒体、弹幕和语音都走双方的数据通道。
