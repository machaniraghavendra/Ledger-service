# H2 database server (TCP mode). The version MUST match the h2 dependency in pom.xml.
FROM eclipse-temurin:17-jre
ADD https://repo1.maven.org/maven2/com/h2database/h2/2.2.224/h2-2.2.224.jar /opt/h2.jar
VOLUME /data
EXPOSE 9092
# -ifNotExists lets the first client create the "ledger" database; data persists in the /data volume.
CMD ["java", "-cp", "/opt/h2.jar", "org.h2.tools.Server", "-tcp", "-tcpAllowOthers", "-ifNotExists", "-baseDir", "/data"]
