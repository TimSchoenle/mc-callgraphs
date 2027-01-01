package de.timscho.mccallgraphs.packer;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProgramNamesTest {

    @Test
    void countsClassesByTheBytesOfTheirNameAndMethodsAsTheClassFileHasThem(@TempDir final Path folder)
            throws IOException {
        final Path jar = folder.resolve("program.jar");
        write(jar, false, "b/B", "b/B", "a/Z", "a/Z", "a/A$B", "a/A$B");

        final ProgramNames names = ProgramNames.read(jar);

        assertThat(names.classes()).containsExactly("a/A$B", "a/Z", "b/B");
        assertThat(names.methods())
                .containsExactly(
                        "a/A$B#second(I)V",
                        "a/A$B#first()V",
                        "a/Z#second(I)V",
                        "a/Z#first()V",
                        "b/B#second(I)V",
                        "b/B#first()V");
    }

    @Test
    void takesTheVersionOfAClassThatJava25Takes(@TempDir final Path folder) throws IOException {
        final Path jar = folder.resolve("program.jar");
        write(
                jar,
                true,
                "a/A",
                "a/A",
                "META-INF/versions/21/a/A",
                "a/Of21",
                "META-INF/versions/9/a/A",
                "a/Of9",
                "META-INF/versions/26/a/A",
                "a/Of26");

        assertThat(ProgramNames.read(jar).classes()).containsExactly("a/Of21");
    }

    @Test
    void takesNoVersionFromAJarThatDoesNotSayItHasSome(@TempDir final Path folder) throws IOException {
        final Path jar = folder.resolve("program.jar");
        write(jar, false, "a/A", "a/A", "META-INF/versions/21/a/A", "a/Of21");

        assertThat(ProgramNames.read(jar).classes()).containsExactly("a/A");
    }

    /** Writes a jar; each pair is the place of a class file and the name of the class in it. */
    private static void write(final Path jar, final boolean hasVersions, final String... pairs) throws IOException {
        final Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (hasVersions) {
            manifest.getMainAttributes().put(Attributes.Name.MULTI_RELEASE, "true");
        }
        try (OutputStream file = Files.newOutputStream(jar);
                JarOutputStream out = new JarOutputStream(file, manifest)) {
            for (int i = 0; i < pairs.length; i += 2) {
                out.putNextEntry(new ZipEntry(pairs[i] + ".class"));
                out.write(type(pairs[i + 1]));
                out.closeEntry();
            }
        }
    }

    private static byte[] type(final String name) {
        return ClassFile.of()
                .build(
                        ClassDesc.ofInternalName(name),
                        type -> type.withMethodBody(
                                        "second",
                                        MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.return_())
                                .withMethodBody(
                                        "first", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> code.return_()));
    }
}
