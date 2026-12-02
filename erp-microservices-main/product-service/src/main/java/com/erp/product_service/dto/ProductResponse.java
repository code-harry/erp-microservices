package com.erp.product_service.dto;

import com.erp.product_service.entity.Category;
import lombok.Builder;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@Builder
public class ProductResponse implements Serializable {

    private Long id;
    private String name;
    private String description;
    private BigDecimal price;
    private Integer stock;
    private Category category;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
