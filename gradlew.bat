@ECHO OFF
SET APP_HOME=%~dp0
SET CLASSPATH=%APP_HOME%gradle\wrapper\gradle-wrapper.jar
IF NOT EXIST "%CLASSPATH%" (
    ECHO Gradle wrapper JAR is missing: %CLASSPATH%
    EXIT /B 1
)
java %JAVA_OPTS% %GRADLE_OPTS% -classpath "%CLASSPATH%" -Dorg.gradle.appname=gradlew org.gradle.wrapper.GradleWrapperMain %*
