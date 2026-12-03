# 图床部署

前台入口为 `/tools/image-host`。现有 `/hotta-api/` 代理将上传、额度查询和图片直链转发到后端 `/api/v1/image-host/`。

图床复用现有 Redis、MySQL 和 MinIO 连接。首次上传时，后端会创建私有桶并配置三个对象前缀的生命周期规则。桶名默认是 `hotta-image-host`，可用 `IMAGE_HOST_BUCKET` 指定专用桶。MinIO 凭据需要该桶的对象读写和删除、桶探测与创建，以及读取和写入生命周期配置的权限。图片链接到期即失效，MinIO 随后异步清理对象。

启动新版后端前，在应用使用的 MySQL 库执行 [建表脚本](sql/image_host_uploads.sql)。从新版开始，每次成功上传会在 `image_host_uploads` 中记录 MinIO 桶和对象路径、上传者 IP、上传时间、到期时间、保留天数、文件类型和大小。两个时间字段以 UTC 存储。图片到期清理后，上传记录仍可在数据库查询。

如果后端经过反向代理，用 `IMAGE_HOST_TRUSTED_PROXIES` 指定受信代理的 IP 或 CIDR，以逗号分隔。公网入口应覆盖客户端传入的 `X-Forwarded-For`，或在可信链路上追加实际对端地址。后端只从已配置的代理读取转发链。直连时按连接对端 IP 计数。

图床按北京时间零点重置额度，每个 IP 每天 20 次，与 OCR 分开计数。上传请求使用 `application/octet-stream`，单张上限 10 MiB。经过 Nginx 时，可为 `/hotta-api/image-host/upload` 将 `client_max_body_size` 配置为 `10m`。
