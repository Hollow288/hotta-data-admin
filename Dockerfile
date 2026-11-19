# 使用官方的 OpenJDK 21 作为基础镜像
FROM eclipse-temurin:21-jdk-jammy

# 使用官方 HTTPS 软件源，避免 GitHub Actions 构建时 HTTP 连接超时。
# 同时兼容传统 sources.list 和 deb822 .sources 文件。
RUN set -eux; \
    find /etc/apt -type f \( -name '*.list' -o -name '*.sources' \) \
        -exec sed -i \
            -e 's|http://archive.ubuntu.com/ubuntu|https://archive.ubuntu.com/ubuntu|g' \
            -e 's|http://security.ubuntu.com/ubuntu|https://security.ubuntu.com/ubuntu|g' \
            {} +; \
    printf '%s\n' \
        'Acquire::Retries "3";' \
        'Acquire::http::Timeout "30";' \
        'Acquire::https::Timeout "30";' \
        > /etc/apt/apt.conf.d/80-network-retries; \
    apt-get -o APT::Update::Error-Mode=any update; \
    apt-get install -y --no-install-recommends fontconfig fonts-noto-cjk; \
    fc-cache -f; \
    rm -rf /var/lib/apt/lists/*

# 设置工作目录
WORKDIR /app

COPY target/hotta-data-admin-0.0.1-SNAPSHOT.jar app.jar

# 设置 JVM 启动参数并启动应用
ENTRYPOINT ["java", "-jar", "app.jar"]
