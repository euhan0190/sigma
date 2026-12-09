# 애플리케이션 이미지. 먼저 ./gradlew build 로 build/libs/sigma-*.jar를 만든다.
FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --uid 10001 sigma
COPY build/libs/sigma-0.0.1-SNAPSHOT.war app.war
USER sigma
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.war"]
