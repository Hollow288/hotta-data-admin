# 图床部署

前台入口为 `/tools/image-host`。现有 `/hotta-api/` 代理将上传和额度查询转发到后端 `/api/v1/image-host/`，上传成功后返回基于 `MINIO_PUBLIC_ENDPOINT` 的公开对象直链（例如 `https://media.ovovk.com/image-host/7d/...`）。

图床复用现有 Redis、MySQL 和 MinIO 连接。首次上传时，后端会自动创建专用桶（默认 `image-host`，可用 `IMAGE_HOST_BUCKET` 覆盖）、配置对象只读公开策略（`s3:GetObject`，禁止列目录）以及 `7d/`、`15d/`、`30d/` 三个前缀的生命周期过期规则。MinIO 凭据需要该桶的对象读写和删除、桶创建、桶策略写入以及生命周期配置读写权限。对象到期后由 MinIO 生命周期规则自动清理。

启动新版后端前，在应用使用的 MySQL 库执行 [建表脚本](sql/image_host_uploads.sql)。从新版开始，每次成功上传会在 `image_host_uploads` 中记录 MinIO 桶和对象路径、上传者 IP、上传时间、到期时间、保留天数、文件类型和大小。两个时间字段以 UTC 存储。图片到期清理后，上传记录仍可在数据库查询。

上传者 IP 与 OCR 等接口一致，通过 `LoginAttemptService.getClientIP` 读取 `X-Forwarded-For` 首项，无转发头时回退连接对端 IP。公网入口 Nginx 应使用 `$remote_addr` 覆盖客户端传入的 `X-Forwarded-For`。

图床按北京时间零点重置额度，每个 IP 每天 20 次，与 OCR 分开计数。上传请求使用 `application/octet-stream`，单张上限 10 MiB。经过 Nginx 时，可为 `/hotta-api/image-host/upload` 将 `client_max_body_size` 配置为 `10m`。
