# 1단계: 빌드. JDK와 Maven으로 jar를 만든 뒤 레이어별로 풀어 둠
FROM eclipse-temurin:17-jdk AS build
WORKDIR /app

# pom.xml만 먼저 복사해 의존성을 받아 둠. 소스만 바뀌면 이 레이어는 캐시 재사용
COPY mvnw pom.xml ./
COPY .mvn .mvn
# Maven Wrapper는 unzip이 없으면 .tar.gz를 받아 체크섬(.zip 기준, distributionSha256Sum)이 맞지 않으므로 설치
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/* \
 && ./mvnw -q -B dependency:go-offline

COPY src src
# 테스트는 CI(ci.yml)에서 따로 실행
RUN ./mvnw -q -B package -DskipTests \
 && java -Djarmode=tools -jar target/moagwa-be-*.jar extract --layers --launcher --destination target/layers

# 2단계: 실행. 로그인된 로컬 Chromium으로 Instagram 공지를 수집할 수 있도록
# Node.js 24와 Playwright Chromium을 함께 포함한다.
FROM node:24-bookworm-slim
WORKDIR /app

# Debian Chromium 경로를 수집기에서 명시적으로 사용한다.
ENV PLAYWRIGHT_CHROMIUM_EXECUTABLE=/usr/bin/chromium

RUN apt-get update \
 && apt-get install -y --no-install-recommends openjdk-17-jre-headless chromium \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system app && useradd --system --gid app app \
 && mkdir uploads && chown app:app uploads

# 패키지 정의를 먼저 복사해 Node/Chromium 레이어를 캐시한다. Playwright의
# 전용 브라우저 다운로드 서버 대신 Debian Chromium을 사용해 빌드 경로를 단순화한다.
COPY instagram-browser-scraper/package.json instagram-browser-scraper/package-lock.json ./instagram-browser-scraper/
RUN cd instagram-browser-scraper \
 && PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 npm ci --omit=dev \
 && chown -R app:app /app/instagram-browser-scraper

COPY instagram-browser-scraper/src ./instagram-browser-scraper/src

# 자주 바뀌지 않는 레이어부터 복사해야 배포 때 바뀐 앱 레이어만 다시 받음
COPY --from=build /app/target/layers/dependencies/ ./
COPY --from=build /app/target/layers/spring-boot-loader/ ./
COPY --from=build /app/target/layers/snapshot-dependencies/ ./
COPY --from=build /app/target/layers/application/ ./

USER app
# 힙 크기를 컨테이너 메모리 제한 기준으로 설정(쿠버네티스 limits와 함께 동작).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
