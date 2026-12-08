package com.skuad.sales.exception;

public class SalesOrderNotFoundException extends RuntimeException {

    public SalesOrderNotFoundException() {
        super("발주를 찾을 수 없습니다.");
    }
}