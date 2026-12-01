package id.adiputera.demo.cms.admin;

import id.adiputera.demo.cms.annotation.MetadataField;
import id.adiputera.demo.cms.annotation.CmsFieldType;
import id.adiputera.demo.cms.dto.ProductDTO;
import id.adiputera.demo.cms.entity.CatalogVersion;
import id.adiputera.demo.cms.entity.Product;
import id.adiputera.demo.cms.mapper.EntityMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ProductModelExtensionTest {

    @Test
    void cmsBackendProductAndDtoAndEnumIncludeExtensions() throws NoSuchFieldException {
        // Entity extension
        Product product = Product.builder()
                .code("PROD-001")
                .name("Sample Product")
                .price(new BigDecimal("99.99"))
                .internalNote("Vendor SLA 24h")
                .build();

        assertThat(product.getInternalNote()).isEqualTo("Vendor SLA 24h");

        Field internalNoteField = Product.class.getDeclaredField("internalNote");
        MetadataField metadataField = internalNoteField.getAnnotation(MetadataField.class);
        assertThat(metadataField).isNotNull();
        assertThat(metadataField.displayName()).isEqualTo("Internal Note");
        assertThat(metadataField.type()).isEqualTo(CmsFieldType.TEXT);

        // DTO extension + shared EntityMapper compatibility
        ProductDTO mappedDto = new EntityMapper().toProductDTO(product);
        assertThat(mappedDto.getCode()).isEqualTo("PROD-001");
        assertThat(mappedDto.getPrice()).isEqualByComparingTo("99.99");

        ProductDTO extendedDto = ProductDTO.builder()
                .code("PROD-001")
                .name("Sample Product")
                .price(new BigDecimal("99.99"))
                .internalNote("Admin DTO note")
                .build();
        assertThat(extendedDto.getInternalNote()).isEqualTo("Admin DTO note");

        // Enum extension
        assertThat(CatalogVersion.values()).containsExactly(
                CatalogVersion.STAGED,
                CatalogVersion.ONLINE,
                CatalogVersion.ARCHIVED
        );
    }
}
