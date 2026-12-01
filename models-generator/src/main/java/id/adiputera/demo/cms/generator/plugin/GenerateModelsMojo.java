package id.adiputera.demo.cms.generator.plugin;

import id.adiputera.demo.cms.generator.Generator;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.plugins.annotations.ResolutionScope;
import org.apache.maven.project.MavenProject;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Maven Mojo that generates JPA entities, enums, and DTOs from *-items.yaml and *-dtos.yaml
 * files discovered on the compile classpath and in local resources, then registers the
 * generated directory as a compile source root.
 */
@Mojo(
        name = "generate",
        defaultPhase = LifecyclePhase.GENERATE_SOURCES,
        requiresDependencyResolution = ResolutionScope.COMPILE,
        threadSafe = true
)
public class GenerateModelsMojo extends AbstractMojo {

    @Parameter(defaultValue = "${project}", readonly = true, required = true)
    private MavenProject project;

    @Parameter(defaultValue = "${project.build.directory}/generated-sources/models", required = true)
    private File outputDirectory;

    @Parameter(defaultValue = "${project.basedir}/src/main/resources", required = true)
    private File resourcesDirectory;

    @Parameter(defaultValue = "true")
    private boolean scanClasspath;

    @Override
    public void execute() throws MojoExecutionException {
        try {
            List<Path> classpathEntries = new ArrayList<>();
            if (scanClasspath) {
                Path ownOutputDir = Paths.get(project.getBuild().getOutputDirectory()).toAbsolutePath().normalize();
                for (String element : project.getCompileClasspathElements()) {
                    Path p = Paths.get(element).toAbsolutePath().normalize();
                    if (!p.equals(ownOutputDir)) {
                        classpathEntries.add(p);
                    }
                }
            }

            Path resDir = resourcesDirectory != null ? resourcesDirectory.toPath() : null;
            Generator.generate(outputDirectory.toPath(), classpathEntries, resDir);
            project.addCompileSourceRoot(outputDirectory.getAbsolutePath());
        } catch (Exception e) {
            throw new MojoExecutionException("Failed to generate models: " + e.getMessage(), e);
        }
    }
}
