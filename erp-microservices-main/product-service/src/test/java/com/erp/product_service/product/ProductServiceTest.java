package com.erp.product_service.product;

import com.erp.product_service.dto.ProductRequest;
import com.erp.product_service.dto.ProductResponse;
import com.erp.product_service.dto.StockUpdateRequest;
import com.erp.product_service.entity.Category;
import com.erp.product_service.entity.Product;
import com.erp.product_service.exception.ProductAlreadyExistsException;
import com.erp.product_service.exception.ResourceNotFoundException;
import com.erp.product_service.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    @InjectMocks
    private ProductService productService;

    private Product product;
    private Pageable pageable;

    @BeforeEach
    void setUp() {
        product = buildProduct(1L, "Widget", 50, new BigDecimal("9.99"), Category.ELECTRONICS);
        pageable = PageRequest.of(0, 20);
    }

    // -------------------------------------------------------------------------
    // getAllProducts
    // -------------------------------------------------------------------------

    @Test
    void getAllProducts_returnsAllMappedResponses() {
        Product other = buildProduct(2L, "Gadget", 10, new BigDecimal("4.99"), Category.OTHER);
        when(productRepository.findAll(pageable)).thenReturn(new PageImpl<>(List.of(product, other)));

        Page<ProductResponse> results = productService.getAllProducts(pageable);

        assertThat(results.getContent()).hasSize(2);
        assertThat(results.getContent()).extracting(ProductResponse::getName)
                .containsExactly("Widget", "Gadget");
    }

    @Test
    void getAllProducts_emptyRepository_returnsEmptyPage() {
        when(productRepository.findAll(pageable)).thenReturn(Page.empty());

        assertThat(productService.getAllProducts(pageable).getContent()).isEmpty();
    }

    // -------------------------------------------------------------------------
    // getProductsByCategory
    // -------------------------------------------------------------------------

    @Test
    void getProductsByCategory_returnsOnlyMatchingCategory() {
        when(productRepository.findByCategory(Category.ELECTRONICS, pageable))
                .thenReturn(new PageImpl<>(List.of(product)));

        Page<ProductResponse> results = productService.getProductsByCategory(Category.ELECTRONICS, pageable);

        assertThat(results.getContent()).hasSize(1);
        assertThat(results.getContent().get(0).getCategory()).isEqualTo(Category.ELECTRONICS);
    }

    // -------------------------------------------------------------------------
    // getProductById
    // -------------------------------------------------------------------------

    @Test
    void getProductById_returnsProduct() {
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));

        ProductResponse response = productService.getProductById(1L);

        assertThat(response.getId()).isEqualTo(1L);
        assertThat(response.getName()).isEqualTo("Widget");
        assertThat(response.getStock()).isEqualTo(50);
        assertThat(response.getPrice()).isEqualByComparingTo("9.99");
        assertThat(response.getCategory()).isEqualTo(Category.ELECTRONICS);
    }

    @Test
    void getProductById_notFound_throwsResourceNotFoundException() {
        when(productRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> productService.getProductById(99L))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("99");
    }

    // -------------------------------------------------------------------------
    // createProduct
    // -------------------------------------------------------------------------

    @Test
    void createProduct_savesAndReturnsResponse() {
        ProductRequest request = productRequest("Widget", 50, new BigDecimal("9.99"), Category.ELECTRONICS);
        when(productRepository.existsByName("Widget")).thenReturn(false);
        when(productRepository.save(any())).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            p.setId(1L);
            p.prePersist();
            return p;
        });

        ProductResponse response = productService.createProduct(request);

        assertThat(response.getId()).isEqualTo(1L);
        assertThat(response.getName()).isEqualTo("Widget");
        assertThat(response.getStock()).isEqualTo(50);
        verify(productRepository).save(any(Product.class));
    }

    @Test
    void createProduct_duplicateName_throwsProductAlreadyExistsException() {
        ProductRequest request = productRequest("Widget", 50, new BigDecimal("9.99"), Category.ELECTRONICS);
        when(productRepository.existsByName("Widget")).thenReturn(true);

        assertThatThrownBy(() -> productService.createProduct(request))
                .isInstanceOf(ProductAlreadyExistsException.class)
                .hasMessageContaining("Widget");

        verify(productRepository, never()).save(any());
    }

    // -------------------------------------------------------------------------
    // updateProduct
    // -------------------------------------------------------------------------

    @Test
    void updateProduct_updatesAllFieldsAndSaves() {
        when(productRepository.findById(1L)).thenReturn(Optional.of(product));
        when(productRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ProductRequest request = productRequest("Widget Pro", 30, new BigDecimal("19.99"), Category.OTHER);
        ProductResponse response = productService.updateProduct(1L, request);

        assertThat(response.getName()).isEqualTo("Widget Pro");
        assertThat(response.getStock()).isEqualTo(30);
        assertThat(response.getPrice()).isEqualByComparingTo("19.99");
        assertThat(response.getCategory()).isEqualTo(Category.OTHER);
    }

    @Test
    void updateProduct_notFound_throwsResourceNotFoundException() {
        when(productRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> productService.updateProduct(99L, productRequest("X", 1, BigDecimal.ONE, Category.OTHER)))
                .isInstanceOf(ResourceNotFoundException.class);

        verify(productRepository, never()).save(any());
    }

    // -------------------------------------------------------------------------
    // deleteProduct
    // -------------------------------------------------------------------------

    @Test
    void deleteProduct_existingProduct_deletesSuccessfully() {
        when(productRepository.existsById(1L)).thenReturn(true);

        productService.deleteProduct(1L);

        verify(productRepository).deleteById(1L);
    }

    @Test
    void deleteProduct_notFound_throwsResourceNotFoundException() {
        when(productRepository.existsById(99L)).thenReturn(false);

        assertThatThrownBy(() -> productService.deleteProduct(99L))
                .isInstanceOf(ResourceNotFoundException.class);

        verify(productRepository, never()).deleteById(any());
    }

    // -------------------------------------------------------------------------
    // adjustStock
    // -------------------------------------------------------------------------

    @Test
    void adjustStock_decrement_reducesStock() {
        when(productRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(product));
        when(productRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ProductResponse response = productService.adjustStock(1L, stockRequest(-10));

        assertThat(response.getStock()).isEqualTo(40);
        verify(productRepository).save(product);
    }

    @Test
    void adjustStock_increment_increasesStock() {
        when(productRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(product));
        when(productRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ProductResponse response = productService.adjustStock(1L, stockRequest(20));

        assertThat(response.getStock()).isEqualTo(70);
    }

    @Test
    void adjustStock_exactlyDepletes_stockBecomesZero() {
        when(productRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(product));
        when(productRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        ProductResponse response = productService.adjustStock(1L, stockRequest(-50));

        assertThat(response.getStock()).isZero();
    }

    @Test
    void adjustStock_oversell_throwsIllegalStateException() {
        when(productRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(product));

        assertThatThrownBy(() -> productService.adjustStock(1L, stockRequest(-51)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Insufficient stock")
                .hasMessageContaining("Widget");

        verify(productRepository, never()).save(any());
    }

    @Test
    void adjustStock_notFound_throwsResourceNotFoundException() {
        when(productRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> productService.adjustStock(99L, stockRequest(-1)))
                .isInstanceOf(ResourceNotFoundException.class);

        verify(productRepository, never()).save(any());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private Product buildProduct(Long id, String name, int stock, BigDecimal price, Category category) {
        Product p = Product.builder()
                .name(name)
                .description("A " + name)
                .price(price)
                .stock(stock)
                .category(category)
                .build();
        p.setId(id);
        p.setCreatedAt(LocalDateTime.now());
        p.setUpdatedAt(LocalDateTime.now());
        return p;
    }

    private ProductRequest productRequest(String name, int stock, BigDecimal price, Category category) {
        ProductRequest r = new ProductRequest();
        r.setName(name);
        r.setDescription("A " + name);
        r.setPrice(price);
        r.setStock(stock);
        r.setCategory(category);
        return r;
    }

    private StockUpdateRequest stockRequest(int delta) {
        return new StockUpdateRequest(delta);
    }
}
