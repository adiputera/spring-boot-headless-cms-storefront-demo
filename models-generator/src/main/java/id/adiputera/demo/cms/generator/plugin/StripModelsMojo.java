package id.adiputera.demo.cms.generator.plugin;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Strips compiled classes corresponding to generated sources from the module's output directory
 * so core library modules (like shared-entities) act as compile-only model providers and never
 * leak duplicate generated classes into downstream service classpaths.
 */
@Mojo(
        name = "strip-models",
        defaultPhase = LifecyclePhase.PROCESS_CLASSES,
        threadSafe = true
)
public class StripModelsMojo extends AbstractMojo {

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${project.build.directory}/generated-sources/models", required = true)
    private File generatedSourcesDirectory;

    @Override
    public void execute() throws MojoExecutionException {
        if (generatedSourcesDirectory == null || !generatedSourcesDirectory.isDirectory()) {
            return;
        }
        Path genRoot = generatedSourcesDirectory.toPath().toAbsolutePath().normalize();
        Path classesRoot = new File(project.getBuild().getOutputDirectory()).toPath().toAbsolutePath().normalize();
        if (!Files.isDirectory(classesRoot)) {
            return;
        }

        try {
            Set<String> generatedClassPrefixes = new HashSet<>();
            try (Stream<Path> stream = Files.walk(genRoot)) {
                List<Path> javaFiles = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".java"))
                        .toList();
                for (Path javaFile : javaFiles) {
                    String rel = genRoot.relativize(javaFile).toString().replace(File.separatorChar, '/');
                    generatedClassPrefixes.add(rel.substring(0, rel.length() - ".java".length()));
                }
            }

            int deleted = 0;
            try (Stream<Path> stream = Files.walk(classesRoot)) {
                List<Path> classFiles = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".class"))
                        .toList();
                for (Path classFile : classFiles) {
                    String rel = classesRoot.relativize(classFile).toString().replace(File.separatorChar, '/');
                    String withoutExt = rel.substring(0, rel.length() - ".class".length());
                    int dollarIdx = withoutExt.indexOf('$');
                    String topLevel = dollarIdx >= 0 ? withoutExt.substring(0, dollarIdx) : withoutExt;
                    if (generatedClassPrefixes.contains(topLevel)) {
                        Files.deleteIfExists(classFile);
                        deleted++;
                    }
                }
            }

            // Clean up empty directories under classesRoot
            try (Stream<Path> stream = Files.walk(classesRoot)) {
                List<Path> dirs = stream
                        .filter(Files::isDirectory)
                        .filter(d -> !d.equals(classesRoot))
                        .sorted(Comparator.reverseOrder())
                        .toList();
                for (Path dir : dirs) {
                    try (Stream<Path> entries = Files.list(dir)) {
                        if (entries.findAny().isEmpty()) {
                            Files.deleteIfExists(dir);
                        }
                    }
                }
            }

            getLog().info("Stripped " + deleted + " generated class file(s) from " + classesRoot);
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to strip generated model classes", e);
        }
    }
}
