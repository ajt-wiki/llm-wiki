package com.ajt.backend.domain.auth;

import com.ajt.backend.domain.auth.dto.AuthMessageResponse;
import com.ajt.backend.domain.auth.dto.AuthUserResponse;
import com.ajt.backend.domain.auth.dto.ChangePasswordRequest;
import com.ajt.backend.domain.auth.dto.LoginRequest;
import com.ajt.backend.domain.auth.dto.LoginResult;
import com.ajt.backend.domain.auth.dto.PasswordResetConfirmRequest;
import com.ajt.backend.domain.auth.dto.PasswordResetRequest;
import com.ajt.backend.domain.auth.dto.PasswordResetRequestResponse;
import com.ajt.backend.domain.auth.dto.PasswordResetVerifyRequest;
import com.ajt.backend.domain.auth.dto.SignupRequest;
import com.ajt.backend.domain.auth.dto.SignupResponse;
import com.ajt.backend.domain.department.Department;
import com.ajt.backend.domain.department.DepartmentRepository;
import com.ajt.backend.domain.member.Member;
import com.ajt.backend.domain.member.MemberRepository;
import com.ajt.backend.domain.member.SignupStatus;
import com.ajt.backend.domain.space.SpaceService;
import com.ajt.backend.global.auth.AccessTokenService;
import com.ajt.backend.global.auth.AuthenticatedMember;
import com.ajt.backend.global.auth.LoginAttemptLimiter;
import com.ajt.backend.global.auth.PasswordResetCodeStore;
import com.ajt.backend.global.auth.PasswordResetRateLimiter;
import com.ajt.backend.global.error.BusinessException;
import com.ajt.backend.global.error.ErrorCode;
import com.ajt.backend.global.mail.EmailSender;
import java.security.SecureRandom;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private static final String PASSWORD_RESET_REQUEST_MESSAGE =
            "입력한 이메일이 등록되어 있다면 비밀번호 재설정 안내를 전송했습니다.";

    private final MemberRepository memberRepository;
    private final DepartmentRepository departmentRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokenService accessTokenService;
    // 수정: 링크 토큰(PasswordResetTokenService) → 인증번호 방식으로 교체. 코드 저장소 + 메일 발송기를 사용한다.
    private final PasswordResetCodeStore passwordResetCodeStore;
    private final PasswordResetRateLimiter passwordResetRateLimiter;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final EmailSender emailSender;
    private final SpaceService spaceService;
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthService(
            MemberRepository memberRepository,
            DepartmentRepository departmentRepository,
            PasswordEncoder passwordEncoder,
            AccessTokenService accessTokenService,
            PasswordResetCodeStore passwordResetCodeStore,
            PasswordResetRateLimiter passwordResetRateLimiter,
            LoginAttemptLimiter loginAttemptLimiter,
            EmailSender emailSender,
            SpaceService spaceService
    ) {
        this.memberRepository = memberRepository;
        this.departmentRepository = departmentRepository;
        this.passwordEncoder = passwordEncoder;
        this.accessTokenService = accessTokenService;
        this.passwordResetCodeStore = passwordResetCodeStore;
        this.passwordResetRateLimiter = passwordResetRateLimiter;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.emailSender = emailSender;
        this.spaceService = spaceService;
    }

    /**
     * AUTH-01 회원가입 요청입니다.
     * 신규 이메일은 pending/inactive로 저장하고, rejected 이메일은 같은 회원 행을 다시 pending으로 돌립니다.
     */
    @Transactional
    public SignupResponse signup(SignupRequest request) {
        String email = Member.normalizeEmail(request.email());
        Department department = findDepartment(request.departmentId());
        String encodedPassword = passwordEncoder.encode(request.password());

        return memberRepository.findByEmail(email)
                .map(member -> resubmitOrThrow(member, department, email, request.name(), encodedPassword))
                .orElseGet(() -> createSignup(department, email, request.name(), encodedPassword));
    }

    /**
     * AUTH-02 로그인입니다.
     * 승인 완료이면서 활성 상태인 회원만 accessToken을 받을 수 있습니다.
     *
     * <p>같은 주소에서 같은 이메일로, 한 주소에서, 여러 주소에서 한 이메일로 여러 번 틀리면 잠시 막는다
     * ({@link LoginAttemptLimiter}). 막힌 동안은 맞는 비밀번호도 확인하지 않고, 이번 실패로 막혔으면 다음 시도를
     * 기다리게 하지 않고 바로 알린다.
     * 없는 이메일도 똑같이 세어, 막히는지로 가입 여부를 알 수 없게 한다.
     */
    @Transactional(readOnly = true)
    public LoginResult login(LoginRequest request, String clientIp) {
        String email = Member.normalizeEmail(request.email());
        loginAttemptLimiter.checkAllowed(email, clientIp);
        Member member = memberRepository.findByEmail(email)
                .filter(found -> passwordEncoder.matches(request.password(), found.getPasswordHash()))
                .filter(this::canLogin)
                .orElse(null);
        if (member == null) {
            loginAttemptLimiter.recordFailure(email, clientIp);
            loginAttemptLimiter.checkAllowed(email, clientIp);
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
        loginAttemptLimiter.recordSuccess(email, clientIp);

        return new LoginResult(
                accessTokenService.createAccessToken(member),
                accessTokenService.expiresInSeconds(),
                AuthUserResponse.from(member, spaceService.membershipsOf(member.getId()))
        );
    }

    /**
     * FR-USR-013 로그인 상태 비밀번호 변경입니다(S15P11B106-98).
     * 인증된 본인 계정에만 적용한다(대상 userId를 받지 않아 타인 계정 변경이 구조적으로 불가능하다).
     * 현재 비밀번호가 일치해야 하며, 새 비밀번호가 현재와 같으면 거절하고, 새 비밀번호는 암호화해 저장한다.
     *
     * <p>바꾸면 그 전에 받은 로그인 쿠키는 모두 통하지 않는다. 바꾼 브라우저는 계속 쓰도록 새 번호로 만든
     * accessToken을 돌려주고, 컨트롤러가 쿠키로 다시 내린다.
     *
     * <p>회원 행을 잠그고 읽는다. 저장할 때 행의 모든 칸을 다시 쓰므로, 비밀번호를 암호화하는 사이 관리자가 비활성화하거나
     * 역할을 내렸으면 잠그지 않을 때 그 변경이 되돌려진다.
     */
    @Transactional
    public String changeMyPassword(AuthenticatedMember loginMember, ChangePasswordRequest request) {
        Member member = memberRepository.findByIdForUpdate(loginMember.memberId())
                .orElseThrow(() -> new BusinessException(ErrorCode.MEMBER_NOT_FOUND));

        if (!passwordEncoder.matches(request.currentPassword(), member.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_CURRENT_PASSWORD);
        }
        if (passwordEncoder.matches(request.newPassword(), member.getPasswordHash())) {
            throw new BusinessException(ErrorCode.NEW_PASSWORD_SAME_AS_CURRENT);
        }

        member.changePassword(passwordEncoder.encode(request.newPassword()));
        return accessTokenService.createAccessToken(member);
    }

    /**
     * AUTH-05 비밀번호 재설정 요청입니다.
     * 수정: 링크 토큰 대신 6자리 인증번호를 만들어 저장하고 이메일로 발송한다.
     * 계정 존재 여부를 숨기기 위해 등록 여부와 관계없이 같은 메시지를 반환한다.
     *
     * <p>트랜잭션을 열지 않는다. 회원을 한 번 읽을 뿐인데, 열어 두면 요청이 끝날 때까지 DB 연결을 쥔다. 메일은
     * {@link EmailSender} 가 따로 보내므로 메일 서버가 느려도 응답은 늦어지지 않는다.
     */
    public PasswordResetRequestResponse requestPasswordReset(PasswordResetRequest request, String clientIp) {
        String email = Member.normalizeEmail(request.email());
        // 수정: 요청 rate limit(429). 이메일·IP 기준으로 과도한 요청을 차단한다(무차별·이메일 폭탄 방지).
        //   주소부터 본다. 이메일부터 세면 이미 막힌 주소가 남의 이메일 한도를 대신 다 써 버릴 수 있다.
        passwordResetRateLimiter.check("ip:" + clientIp);
        passwordResetRateLimiter.check("email:" + email);
        // 승인 전이거나 비활성화된 계정은 비밀번호를 바꿔도 로그인할 수 없다.
        memberRepository.findByEmail(email).filter(this::canLogin).ifPresent(member -> {
            String code = generateCode();
            passwordResetCodeStore.save(email, code);
            emailSender.sendPasswordResetCode(member.getEmail(), code);
        });
        return new PasswordResetRequestResponse(PASSWORD_RESET_REQUEST_MESSAGE);
    }

    /**
     * AUTH-06a 인증번호 확인입니다. (신규)
     * 인증번호가 유효하면 프론트가 비밀번호 수정 화면으로 진행한다. 실제 변경은 resetPassword에서 다시 확인한다.
     */
    @Transactional(readOnly = true)
    public AuthMessageResponse verifyResetCode(PasswordResetVerifyRequest request) {
        String email = Member.normalizeEmail(request.email());
        if (!passwordResetCodeStore.matches(email, request.code())) {
            throw new BusinessException(ErrorCode.INVALID_OR_EXPIRED_RESET_CODE);
        }
        return new AuthMessageResponse("인증번호가 확인되었습니다.");
    }

    /**
     * AUTH-06 비밀번호 재설정입니다.
     * 수정: 인증번호가 유효하면 새 비밀번호로 바꾸고, 사용한 인증번호는 즉시 폐기한다.
     * 바꾸면 그 전에 받은 로그인 쿠키는 모두 통하지 않는다(누가 쓰고 있던 세션도 끊긴다).
     * 회원 행을 잠그는 까닭은 {@link #changeMyPassword} 와 같다.
     */
    @Transactional
    public void resetPassword(PasswordResetConfirmRequest request) {
        String email = Member.normalizeEmail(request.email());
        if (!passwordResetCodeStore.matches(email, request.code())) {
            throw new BusinessException(ErrorCode.INVALID_OR_EXPIRED_RESET_CODE);
        }
        Member member = memberRepository.findByEmailForUpdate(email)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_OR_EXPIRED_RESET_CODE));

        member.changePassword(passwordEncoder.encode(request.newPassword()));
        passwordResetCodeStore.remove(email);
    }

    private SignupResponse createSignup(
            Department department,
            String email,
            String name,
            String encodedPassword
    ) {
        try {
            Member member = memberRepository.save(Member.signup(department, email, name, encodedPassword));
            return SignupResponse.from(member);
        } catch (DataIntegrityViolationException exception) {
            throw new BusinessException(ErrorCode.SIGNUP_ALREADY_PENDING);
        }
    }

    private SignupResponse resubmitOrThrow(
            Member member,
            Department department,
            String email,
            String name,
            String encodedPassword
    ) {
        if (member.getSignupStatus() == SignupStatus.PENDING) {
            throw new BusinessException(ErrorCode.SIGNUP_ALREADY_PENDING);
        }
        if (member.getSignupStatus() == SignupStatus.APPROVED) {
            throw new BusinessException(ErrorCode.SIGNUP_ALREADY_APPROVED);
        }

        member.resubmitSignup(department, email, name, encodedPassword);
        return SignupResponse.from(member);
    }

    private Department findDepartment(String departmentId) {
        Long id = parseDepartmentId(departmentId);
        return departmentRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.DEPARTMENT_NOT_FOUND));
    }

    private Long parseDepartmentId(String departmentId) {
        try {
            return Long.valueOf(departmentId);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST, "부서 ID는 숫자 문자열이어야 합니다.");
        }
    }

    private boolean canLogin(Member member) {
        // 로그인 가능 여부 판정은 Member.isLoginAllowed() 한 곳으로 통일한다(인증 필터의 매 요청 재검증과 동일 기준, S15P11B106-198).
        return member.isLoginAllowed();
    }

    // 수정: 6자리 인증번호(000000~999999)를 생성한다.
    private String generateCode() {
        return String.format("%06d", secureRandom.nextInt(1_000_000));
    }
}
