FROM node:22-alpine AS dashboard
WORKDIR /app/dashboard
COPY dashboard/package*.json ./
RUN npm ci --no-fund --no-audit
COPY dashboard ./
RUN npm run build

FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY src src
COPY --from=dashboard /app/src/main/resources/static src/main/resources/static
RUN ./mvnw -q package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre
RUN useradd --system ledgerline
USER ledgerline
COPY --from=build /app/target/ledgerline-*.jar /ledgerline.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/ledgerline.jar"]
