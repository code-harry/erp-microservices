package com.erp.order_service.client;

import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class StockUpdateRequest {
    private Integer delta;
}
