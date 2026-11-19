# 用户名接口字段

与 Fish SSO 及 `fishCoins-vue` 对齐，对外统一使用 `preferred_username`：

- 密码登录 `POST /api/v1/auth/login` 请求：`{"preferred_username":"alice","password":"..."}`。
- 密码登录、SSO 兑换及刷新令牌的响应：`data.user` 为 `{"userId":42,"preferred_username":"alice","roles":["ROLE_USER"]}`。
- SSO 服务读取 `/sso/userinfo` 的 `preferred_username`，并继续验证其 `sub` 与已验签 ID Token 的 `sub` 相同。

不提供旧字段别名。前后端需同步部署。业务库的 `user.username` 和 Spring Security 内部接口仍用于本地账号认证，无需迁移本地用户表；本次修改的是 API 和 OIDC 声明边界。用户身份仍由本地 `userId` 表示。

运行 `SsoUsernameClaimsTest` 可通过本地模拟 OIDC Provider 验证签名、声明读取、旧字段拒绝、身份一致性与停用账号检查，不连接实际 SSO、数据库或 Redis。
