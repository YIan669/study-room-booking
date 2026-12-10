# syntax=docker/dockerfile:1

# 构建阶段
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
# 阿里云镜像加速依赖下载；/root/.m2 用 BuildKit 缓存挂载，改源码不会重复下载
COPY docker/maven-settings.xml /build/maven-settings.xml
COPY pom.xml .
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -s /build/maven-settings.xml -Dmaven.test.skip=true package

# 运行阶段
FROM eclipse-temurin:17-jre
ENV TZ=Asia/Shanghai
WORKDIR /app
COPY --from=build /build/target/*.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-Duser.timezone=Asia/Shanghai", "-jar", "/app/app.jar"]
