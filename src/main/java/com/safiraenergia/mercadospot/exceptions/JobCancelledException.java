package com.safiraenergia.mercadospot.exceptions;

public class JobCancelledException extends RuntimeException {
    public JobCancelledException(String message) {
        super(message);
    }
}
