package com.example.elibrary.shared;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Business errors an endpoint can return. {@link OpenApiConfig} turns them into documented responses. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Errors {

    ErrorCode[] value();
}
