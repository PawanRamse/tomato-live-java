FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY pom.xml .
COPY src src
RUN mvn -B -ntp package

FROM eclipse-temurin:21-jre
RUN useradd --create-home tomato && mkdir /data && chown tomato /data
COPY --from=build /src/target/tomato-live-1.0.0.jar /app.jar
USER tomato
ENV DB_PATH=/data/tomato.db
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app.jar"]
