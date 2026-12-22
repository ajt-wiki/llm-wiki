package com.ajt.backend.domain.auth.dto;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;

/**
 * 새로 정하는 비밀번호의 규칙입니다. 가입·변경·재설정이 함께 쓴다. 화면의 {@code passwordSchema} 와 같아야 한다.
 *
 * <p>글자 수와 따로 바이트 수도 본다. BCrypt 는 72바이트를 넘으면 예외를 던지는데, 한글은 한 글자가 세 바이트라
 * 64자 안에서도 넘을 수 있다.
 */
@Size(min = 8, max = 64, message = "비밀번호는 8자 이상 64자 이하로 입력해주세요.")
@Pattern(
        regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[^A-Za-z0-9]).+$",
        message = "비밀번호는 대문자·소문자·숫자·특수문자를 각각 포함해야 합니다."
)
@Constraint(validatedBy = NewPassword.WithinBcryptLimit.class)
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface NewPassword {

    String message() default "비밀번호가 너무 깁니다. 한글은 영문보다 길게 계산되니 줄여서 입력해주세요.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class WithinBcryptLimit implements ConstraintValidator<NewPassword, String> {

        private static final int BCRYPT_MAX_BYTES = 72;

        @Override
        public boolean isValid(String password, ConstraintValidatorContext context) {
            return password == null || password.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_BYTES;
        }
    }
}
