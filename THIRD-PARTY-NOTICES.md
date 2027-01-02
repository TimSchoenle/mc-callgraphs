# Third-party notices

This repository holds few files of other projects, and some texts of Tai-e. They are named under [In this repository](#in-this-repository). Everything else is fetched when it is needed.

## The game

Nothing of Minecraft is part of this repository. Minecraft belongs to Mojang and Microsoft. This project is not connected with them, and they have not approved it. Our licences cover our own work only. They
give you no rights to the game.

## The solver

The graphs are made with our fork of **Tai-e** (<https://github.com/pascal-lab/Tai-e>). Copyright (C) 2022 Tian Tan and Yue Li. Licence: GNU Lesser General
Public License 3.0 or later. Our changes to it are under the same licence, and their source is public: <https://github.com/TimSchoenle/Tai-e>.

### Code of others inside the jar of the fork

The jar of our fork holds eight class files of two other projects. The authors of Tai-e changed these classes, and Tai-e carries them as finished jars in its folder `lib`. We found
no source of the changed classes there. The build of the fork, which Gradle starts here, puts them into the jar. No release holds this jar, and none will as long as they are in it.

| Project | Classes | Licence of the project |
|---|---|---|
| **Soot**, <https://github.com/soot-oss/soot> | `soot.Main`, `soot.PackManager` and four in `soot.JastAddJ` | GNU Lesser General Public License 2.1 |
| **FlowDroid**, <https://github.com/secure-software-engineering/FlowDroid> | two in `soot.jimple.infoflow.android.resources` | GNU Lesser General Public License 2.1 |

### Libraries the solver uses

None of these libraries is in this repository or in a release. Gradle or the tool fetches each from its own publisher, as a file of its own. One of them, Jasmin, is under the GNU General Public License 2.0. So
there is no single jar that holds the solver and its libraries, and there will be none.

The list was taken from the graph of 1 January 2027. The licences are those the authors name in the project files on Maven Central, read on the same day.

| Library | Licence named there |
|---|---|
| `ca.mcgill.sable:jasmin:3.0.3` | GNU General Public License 2.0 |
| `ca.mcgill.sable:java_cup:0.9.2` | Standard ML of New Jersey License |
| `ca.mcgill.sable:polyglot:2006` | GNU Lesser General Public License 2.1 |
| `com.esotericsoftware:kryo:5.6.0` | BSD, 3 clauses |
| `com.esotericsoftware:minlog:1.3.1` | BSD, 3 clauses |
| `com.esotericsoftware:reflectasm:1.11.9` | BSD, 3 clauses |
| `com.fasterxml.jackson.core:jackson-annotations:2.22` | Apache License 2.0 |
| `com.fasterxml.jackson.core:jackson-core:2.22.4` | Apache License 2.0 |
| `com.fasterxml.jackson.core:jackson-databind:2.22.4` | Apache License 2.0 |
| `com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.22.4` | Apache License 2.0 |
| `com.google.code.findbugs:jsr305:3.0.2` | Apache License 2.0 |
| `com.google.code.gson:gson:2.8.9` | Apache License 2.0 |
| `com.google.errorprone:error_prone_annotations:2.28.0` | Apache License 2.0 |
| `com.google.guava:failureaccess:1.0.2` | Apache License 2.0 |
| `com.google.guava:guava:33.3.0-jre` | Apache License 2.0 |
| `com.google.guava:listenablefuture:9999.0-empty-to-avoid-conflict-with-guava` | Apache License 2.0 |
| `com.google.j2objc:j2objc-annotations:1.3` | Apache License 2.0 |
| `com.google.protobuf:protobuf-java-util:3.21.2` | BSD, 3 clauses |
| `com.google.protobuf:protobuf-java:3.25.5` | BSD, 3 clauses |
| `com.sun.istack:istack-commons-runtime:3.0.7` | CDDL 1.1 + GPL 2 with classpath exception |
| `com.sun.xml.fastinfoset:FastInfoset:1.2.15` | Apache License 2.0 |
| `commons-io:commons-io:2.17.0` | Apache License 2.0 |
| `de.fraunhofer.sit.sse.flowdroid:soot-infoflow-android:2.14.1` | GNU Lesser General Public License 2.1 |
| `de.fraunhofer.sit.sse.flowdroid:soot-infoflow:2.14.1` | GNU Lesser General Public License 2.1 |
| `de.upb.cs.swt:axml:2.1.3` | Apache License 2.0 |
| `de.upb.cs.swt:heros:1.2.3` | GNU Lesser General Public License 2.1 |
| `info.picocli:picocli:4.7.7` | Apache License 2.0 |
| `javax.activation:javax.activation-api:1.2.0` | CDDL/GPLv2+CE |
| `javax.annotation:javax.annotation-api:1.3.2` | CDDL + GPLv2 with classpath exception |
| `javax.xml.bind:jaxb-api:2.4.0-b180830.0359` | CDDL 1.1 + GPL 2 with classpath exception |
| `net.sf.trove4j:core:3.1.0` | GNU Lesser General Public License 2.1 |
| `org.apache.logging.log4j:log4j-api:2.26.1` | Apache License 2.0 |
| `org.apache.logging.log4j:log4j-core:2.26.1` | Apache License 2.0 |
| `org.apache.logging.log4j:log4j-slf4j2-impl:2.26.1` | Apache License 2.0 |
| `org.checkerframework:checker-qual:3.43.0` | The MIT License |
| `org.functionaljava:functionaljava:4.2` | BSD, 3 clauses |
| `org.glassfish.jaxb:jaxb-runtime:2.4.0-b180830.0438` | CDDL+GPL License |
| `org.glassfish.jaxb:txw2:2.4.0-b180830.0438` | CDDL+GPL License |
| `org.jspecify:jspecify:1.0.1` | Apache License 2.0 |
| `org.jvnet.staxex:stax-ex:1.8` | Dual license consisting of the CDDL v1.1 and GPL v2 |
| `org.objenesis:objenesis:3.3` | Apache License 2.0 |
| `org.ow2.asm:asm-analysis:9.8` | BSD, 3 clauses |
| `org.ow2.asm:asm-commons:9.8` | BSD, 3 clauses |
| `org.ow2.asm:asm-tree:9.8` | BSD, 3 clauses |
| `org.ow2.asm:asm-util:9.8` | BSD, 3 clauses |
| `org.ow2.asm:asm:9.10.1` | BSD, 3 clauses |
| `org.slf4j:slf4j-api:2.0.20` | MIT |
| `org.smali:dexlib2:2.5.2` | BSD, 3 clauses |
| `org.soot-oss:soot:4.4.1` | GNU Lesser General Public License 2.1 |
| `org.yaml:snakeyaml:2.5` | Apache License 2.0 |
| `xmlpull:xmlpull:1.1.3.4d_b4_min` | Public Domain |

## The plugin for Gradle

It uses one library to unpack the files of a release: **XZ for Java** (`org.tukaani:xz:1.13`), by Lasse Collin and others, <https://tukaani.org/xz/java.html>. Licence named on
Maven Central: 0BSD. Gradle fetches it from there as a file of its own.

## In this repository

**Gradle wrapper** (`gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar`), by the Gradle authors. Apache License 2.0.

**Message texts of Tai-e** (`solve/messages.tsv`). The list names the messages the solver can write, so that a new one is noticed. Most of them stand in the sources of Tai-e or of
our fork. Copyright (C) 2022 Tian Tan and Yue Li. GNU Lesser General Public License 3.0 or later.

**Licence texts.** `COPYING` and `COPYING.LESSER` come from the Free Software Foundation, `LICENSE-DATA` from Creative Commons.

## Used for building only

These tools are fetched by Gradle. None of them is part of a release.

| Tool | Licence named there |
|---|---|
| `com.diffplug.spotless:spotless-plugin-gradle:8.10.2` | Apache License 2.0 |
| `com.gradle.publish:plugin-publish-plugin:2.2.1` | Apache License, Version 2.0 |
| `com.google.errorprone:error_prone_core:2.50.0` | Apache License 2.0 |
| `com.palantir.javaformat:palantir-java-format:2.99.0` | Apache License 2.0 |
| `com.puppycrawl.tools:checkstyle:14.1.0` | LGPL-2.1-or-later |
| `com.uber.nullaway:nullaway:0.14.1` | The MIT License |
| `net.ltgt.gradle:gradle-errorprone-plugin:5.1.1` | Apache License 2.0 |
| `org.assertj:assertj-core:3.27.7` | Apache License 2.0 |
| `org.jspecify:jspecify:1.0.0` | Apache License 2.0 |
| `org.junit.jupiter:junit-jupiter:6.1.3` | Eclipse Public License v2.0 |
| `com.github.TimSchoenle.actions:checkstyle-library` (rules for Checkstyle) | MIT |
