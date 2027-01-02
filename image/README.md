# QALIPSIS image with all the plugins

Docker image `ghcr.io/qalipsis/qalipsis` running QALIPSIS with all the plugins of this repository, to execute
declarative scenarios (YAML or JSON) without building a project. The QALIPSIS runtime it holds is dual-licensed
AGPL-3.0 or commercial; the plugins are Apache-2.0.

## Purpose

Declarative scenarios need no compilation, only a runtime with the plugins they use. The image holds the QALIPSIS
runtime (head and factory, for the standalone and cluster modes, and the web application), all the plugins and the
clients of the brokers of the Jakarta messaging plugin, in the versions of the user BOM (`qalipsis-platform`).

## Quick start

The scenario files of the directory `/app/scenarios` are loaded at start:

```shell
docker run --rm -v "$PWD/scenarios:/app/scenarios:ro" ghcr.io/qalipsis/qalipsis:latest --autostart -c my.property=value
```

Other commands of the runtime:

* `--step-types` lists the step types available in the image.
* `--validate` validates the scenarios without running them.
* `--gui` starts the web application on the port 8400 (publish it with `-p 8400:8400`).

## Configuration

| Element                     | Use                                                                                    |
|-----------------------------|----------------------------------------------------------------------------------------|
| `/app/scenarios`            | Directory of the scenario files, all loaded at start.                                  |
| `/app/config/qalipsis.yml`  | Configuration file of QALIPSIS, to mount; `-c key=value` sets a single property.       |
| `/app/libs`                 | Libraries of the classpath; mount additional JARs there, e.g. a client of a broker.    |
| `QALIPSIS_MAX_HEAP`         | Maximal heap of the JVM, `2g` by default; also `QALIPSIS_MIN_HEAP`, `JAVA_OPTS`.       |
| `LOGGING_LEVEL`             | Level of the logs in the console, `INFO` by default.                                   |

## Clients of the messaging brokers

The image holds the Jakarta clients of ActiveMQ classic (`activemq-client-jakarta`), Artemis
(`artemis-jakarta-client`), AMQP (`qpid-jms-client` 2.x) and Amazon SQS (`amazon-sqs-java-messaging-lib` 2.1.x), used
by the steps `jakarta.*`. The steps `jms.*` use the javax clients of the same brokers, bundled and relocated into the
JMS plugin (`qalipsis-plugin-jms-bundle`), so that both work out of the box.

The IBM MQ clients are proprietary and not redistributed. To use IBM MQ, mount `com.ibm.mq.jakarta.client` (or
`com.ibm.mq.allclient` for `jms.*`) into `/app/libs`, or derive the image:

```dockerfile
FROM ghcr.io/qalipsis/qalipsis:latest
COPY com.ibm.mq.jakarta.client-9.4.5.1.jar /app/libs/
```

## Build

```shell
./gradlew :qalipsis-image:buildImage       # Image for the platform of the local Docker engine
./gradlew :qalipsis-image:integrationTest  # Smoke tests of the image (step types, Netty HTTP, Jakarta messaging)
./gradlew :qalipsis-image:scenariosTest    # Publication of the events, meters and reports by the plugins
./gradlew :qalipsis-image:checkLicense     # Licenses of all the libraries of the image
```

The workflow `.github/workflows/image.yml` publishes the multi-architecture image (amd64, arm64) for each change of
the branches `main` (version and `latest`) and `develop/*` (version and `snapshot`).

## Native executable

`./gradlew :qalipsis-image:nativeCompile` compiles the libraries of the image as a GraalVM native executable. It takes
several minutes and up to 12 GB of memory: it is done by the workflow `.github/workflows/native-executable.yml`, on demand,
when the label `native` is set on a pull request and for each release. The workflow then runs the declarative scenarios of
each plugin with the executable:

```shell
./gradlew :qalipsis-plugin-kafka:nativeScenariosTest -PqalipsisNativeExecutable=<path of the executable>
```

A class only used by reflection (model read or written as JSON, class or resource loaded by name) has to be registered in
the file `src/main/resources/META-INF/native-image/io.qalipsis.plugin/<module>/reachability-metadata.json` of its plugin, as well
as the ones of the libraries without metadata of their own. `NativeMetadataTest` lists the introspected models of the
plugins that are missing.
