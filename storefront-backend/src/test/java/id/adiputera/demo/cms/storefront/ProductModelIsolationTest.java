package id.adiputera.demo.cms.storefront;

import id.adiputera.demo.cms.dto.ProductDTO;
import id.adiputera.demo.cms.entity.CatalogVersion;
import id.adiputera.demo.cms.entity.Product;
import id.adiputera.demo.cms.mapper.EntityMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductModelIsolationTest {

    @Test
    void storefrontModelsRemainIsolatedFromCmsExtensions() {
        // Entity isolation
        assertThatThrownBy(() -> Product.class.getDeclaredField("internalNote"))
                .isInstanceOf(NoSuchFieldException.class);

        // DTO isolation
        assertThatThrownBy(() -> ProductDTO.class.getDeclaredField("internalNote"))
                .isInstanceOf(NoSuchFieldException.class);

        // Enum isolation
        assertThat(CatalogVersion.values()).containsExactly(
                CatalogVersion.STAGED,
                CatalogVersion.ONLINE
        );

        Product product = Product.builder()
                .code("PROD-001")
                .name("Sample Product")
                .price(new BigDecimal("99.99"))
                .build();

        ProductDTO dto = new EntityMapper().toProductDTO(product);
        assertThat(dto.getCode()).isEqualTo("PROD-001");
        assertThat(dto.getName()).isEqualTo("Sample Product");
    }
}
