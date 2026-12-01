package id.adiputera.demo.cms.generator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GeneratorTest {

    @TempDir
    Path tempDir;

    @Test
    void mergesNestedMetadataDisablesValidationAndDeduplicatesIndexes() throws Exception {
        Path baseYaml = tempDir.resolve("base-items.yaml");
        Path extYaml = tempDir.resolve("ext-items.yaml");
        Path outDir = tempDir.resolve("out");

        Files.writeString(baseYaml, """
                models:
                  Item:
                    package: com.example.entity
                    table: items
                    indexes:
                      - name: idx_item_code
                        columns: ["code"]
                        unique: false
                    attributes:
                      code:
                        type: String
                        validation:
                          notBlank: "Code required"
                          size:
                            max: 50
                        metadataField:
                          displayName: "Code"
                          type: STRING
                          required: true
                      children:
                        type: List<Item>
                        relation:
                          type: OneToMany
                          mappedBy: parent
                          cascade:
                            - PERSIST
                            - MERGE
                """, StandardCharsets.UTF_8);

        Files.writeString(extYaml, """
                models:
                  Item:
                    indexes:
                      - name: idx_item_code
                        columns: ["code"]
                        unique: true
                    attributes:
                      code:
                        validation:
                          notBlank: false
                          pattern:
                            regexp: "^[A-Z0-9-]+$"
                            message: "Alphanumeric only"
                        metadataField:
                          displayName: "Item Code"
                      contactEmail:
                        type: String
                        validation:
                          email: true
                      publishedAt:
                        type: OffsetDateTime
                """, StandardCharsets.UTF_8);

        Generator.generate(outDir.toString(), List.of(baseYaml.toString(), extYaml.toString()));

        String generated = Files.readString(outDir.resolve("com/example/entity/Item.java"), StandardCharsets.UTF_8);
        assertThat(generated)
                .doesNotContain("@NotBlank")
                .contains("@Pattern(regexp = \"^[A-Z0-9-]+$\", message = \"Alphanumeric only\")")
                .contains("@Email")
                .contains("import java.time.OffsetDateTime;")
                .contains("cascade = {CascadeType.PERSIST, CascadeType.MERGE}")
                .contains("displayName = \"Item Code\"")
                .contains("required = true")
                .containsOnlyOnce("idx_item_code")
                .contains("unique = true");
    }

    @Test
    void cleansStaleGeneratedFilesWhenModelIsRemoved() throws Exception {
        Path yaml = tempDir.resolve("v1-items.yaml");
        Path outDir = tempDir.resolve("out");

        Files.writeString(yaml, """
                models:
                  KeepMe:
                    package: com.example.entity
                    table: keep_me
                    attributes:
                      name:
                        type: String
                  RemoveMe:
                    package: com.example.entity
                    table: remove_me
                    attributes:
                      name:
                        type: String
                """, StandardCharsets.UTF_8);

        Generator.generate(outDir.toString(), List.of(yaml.toString()));
        assertThat(outDir.resolve("com/example/entity/RemoveMe.java")).exists();

        Files.writeString(yaml, """
                models:
                  KeepMe:
                    package: com.example.entity
                    table: keep_me
                    attributes:
                      name:
                        type: String
                """, StandardCharsets.UTF_8);

        Generator.generate(outDir.toString(), List.of(yaml.toString()));
        assertThat(outDir.resolve("com/example/entity/KeepMe.java")).exists();
        assertThat(outDir.resolve("com/example/entity/RemoveMe.java")).doesNotExist();
    }

    @Test
    void failsFastOnInvalidMetadataFieldTypeOrUnknownTargetEntity() throws Exception {
        Path invalidTypeYaml = tempDir.resolve("invalid-type-items.yaml");
        Path outDir = tempDir.resolve("out");

        Files.writeString(invalidTypeYaml, """
                models:
                  Broken:
                    package: com.example.entity
                    table: broken
                    attributes:
                      title:
                        type: String
                        metadataField:
                          displayName: "Title"
                          type: INVALID_TYPE
                """, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> Generator.generate(outDir.toString(), List.of(invalidTypeYaml.toString())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("INVALID_TYPE");

        Path unknownTargetYaml = tempDir.resolve("unknown-target-items.yaml");
        Files.writeString(unknownTargetYaml, """
                models:
                  BrokenRef:
                    package: com.example.entity
                    table: broken_ref
                    attributes:
                      refId:
                        type: String
                        metadataField:
                          displayName: "Ref"
                          type: REFERENCE
                          targetEntity: DoesNotExist
                """, StandardCharsets.UTF_8);

        assertThatThrownBy(() -> Generator.generate(outDir.toString(), List.of(unknownTargetYaml.toString())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DoesNotExist");
    }

    @Test
    void autoRegistersComponentTypeAndPolymorphicDtoSubTypes() throws Exception {
        Path itemsYaml = tempDir.resolve("comp-items.yaml");
        Path dtosYaml = tempDir.resolve("comp-dtos.yaml");
        Path outDir = tempDir.resolve("out");

        Files.writeString(itemsYaml, """
                models:
                  Component:
                    package: id.adiputera.demo.cms.entity
                    isAbstract: true
                    table: components
                  HeroComponent:
                    package: id.adiputera.demo.cms.entity.component
                    table: hero_components
                    component:
                      type: HERO
                      displayName: "Hero"
                      description: "Hero block"
                    attributes:
                      heading:
                        type: String
                """, StandardCharsets.UTF_8);

        Files.writeString(dtosYaml, """
                dtos:
                  ComponentDTO:
                    package: id.adiputera.demo.cms.dto
                    isAbstract: true
                    polymorphic:
                      property: type
                      visible: true
                    attributes:
                      type:
                        type: String
                  HeroComponentDTO:
                    package: id.adiputera.demo.cms.dto
                    extends: ComponentDTO
                    componentType: HERO
                    attributes:
                      heading:
                        type: String
                """, StandardCharsets.UTF_8);

        Generator.generate(outDir.toString(), List.of(itemsYaml.toString(), dtosYaml.toString()));

        String enumSrc = Files.readString(outDir.resolve("id/adiputera/demo/cms/entity/ComponentType.java"), StandardCharsets.UTF_8);
        String dtoSrc = Files.readString(outDir.resolve("id/adiputera/demo/cms/dto/ComponentDTO.java"), StandardCharsets.UTF_8);

        assertThat(enumSrc).contains("HERO");
        assertThat(dtoSrc).contains("@JsonSubTypes.Type(value = HeroComponentDTO.class, name = \"HERO\")");
    }

    @Test
    void supportsCustomImportsAutoExtendBaseModelAndMappedSuperclass() throws Exception {
        Path itemsYaml = tempDir.resolve("custom-items.yaml");
        Path dtosYaml = tempDir.resolve("custom-dtos.yaml");
        Path outDir = tempDir.resolve("out");

        Files.writeString(itemsYaml, """
                imports:
                  - "com.fasterxml.jackson.annotation.JsonIgnore"

                models:
                  BaseAuditedModel:
                    package: com.example.entity
                    isAbstract: true
                    mappedSuperclass: true
                    imports:
                      - "org.springframework.data.jpa.domain.support.AuditingEntityListener"
                    annotations:
                      - "@EntityListeners(AuditingEntityListener.class)"
                    attributes:
                      id:
                        type: Long
                        isPrimaryKey: true

                  AutoExtendedEntity:
                    package: com.example.entity
                    table: auto_entities
                    attributes:
                      secret:
                        type: String
                        annotations:
                          - "@JsonIgnore"

                  StandaloneEntity:
                    package: com.example.entity
                    table: standalone_entities
                    extends: none
                    attributes:
                      code:
                        type: String
                """, StandardCharsets.UTF_8);

        Files.writeString(dtosYaml, """
                imports:
                  - "io.swagger.v3.oas.annotations.media.Schema"

                dtos:
                  SampleDTO:
                    package: com.example.dto
                    annotations:
                      - '@Schema(description = "Sample DTO")'
                    attributes:
                      name:
                        type: String
                """, StandardCharsets.UTF_8);

        Generator.generate(outDir.toString(), List.of(itemsYaml.toString(), dtosYaml.toString()));

        String baseSrc = Files.readString(outDir.resolve("com/example/entity/BaseAuditedModel.java"), StandardCharsets.UTF_8);
        String autoSrc = Files.readString(outDir.resolve("com/example/entity/AutoExtendedEntity.java"), StandardCharsets.UTF_8);
        String standaloneSrc = Files.readString(outDir.resolve("com/example/entity/StandaloneEntity.java"), StandardCharsets.UTF_8);
        String dtoSrc = Files.readString(outDir.resolve("com/example/dto/SampleDTO.java"), StandardCharsets.UTF_8);

        assertThat(baseSrc)
                .contains("import jakarta.persistence.MappedSuperclass;")
                .contains("import org.springframework.data.jpa.domain.support.AuditingEntityListener;")
                .contains("@MappedSuperclass")
                .contains("@EntityListeners(AuditingEntityListener.class)")
                .doesNotContain("@Entity\n")
                .contains("public abstract class BaseAuditedModel {");

        assertThat(autoSrc)
                .contains("import com.fasterxml.jackson.annotation.JsonIgnore;")
                .contains("import id.adiputera.demo.cms.entity.ItemModel;")
                .contains("public class AutoExtendedEntity extends ItemModel {")
                .contains("@JsonIgnore");

        assertThat(standaloneSrc)
                .contains("public class StandaloneEntity {")
                .doesNotContain("extends ItemModel");

        assertThat(dtoSrc)
                .contains("import io.swagger.v3.oas.annotations.media.Schema;")
                .contains("@Schema(description = \"Sample DTO\")")
                .doesNotContain("JsonIgnore");
    }
}
