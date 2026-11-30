package com.chilsuitjo.back.global.error;

import jakarta.persistence.OptimisticLockException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * 모든 예외를 RFC 9457 Problem Details + {@code code} 칸으로 바꾼다(명세 4-10). 예외 이름, SQL, 스택 같은 서버 내부 정보는 응답에
 * 넣지 않는다.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  @ExceptionHandler(BusinessException.class)
  ResponseEntity<ProblemDetail> handleBusiness(BusinessException e) {
    ErrorCode code = e.errorCode();
    ResponseEntity.BodyBuilder response = ResponseEntity.status(code.status());
    e.retryAfter()
        .ifPresent(wait -> response.header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds(wait))));
    ProblemDetail body = problem(code, code.status(), null);
    e.photoIndex().ifPresent(index -> body.setProperty("photoIndex", index));
    e.duplicate()
        .ifPresent(duplicate -> {
          body.setProperty("duplicateOf", duplicate.existingId());
          body.setProperty("similar", duplicate.similar());
        });
    return response.body(body);
  }

  /** 초 단위로 올림하고, 0초 이하는 1초로 둔다(바로 다시 눌러 같은 오류가 나지 않게). */
  static long seconds(Duration wait) {
    long seconds = wait.toSeconds() + (wait.toNanosPart() > 0 ? 1 : 0);
    return Math.max(1, seconds);
  }

  /**
   * 상태 행의 {@code version}이 달라 저장이 실패했다(낙관적 잠금, 04 "동시에 누름"). 명세 4-0 "동시 수정"대로 {@code 409
   * VERSION_CONFLICT}로 돌려준다. 다른 쪽이 먼저 바꾼 것이라 서버 오류가 아니다. pipeline 안에서 났으면 트랜잭션은 이미 되돌려져 행동 기록도 남지
   * 않는다.
   */
  @ExceptionHandler({OptimisticLockingFailureException.class, OptimisticLockException.class})
  ResponseEntity<ProblemDetail> handleVersionConflict(Exception e) {
    log.info("동시 수정으로 저장하지 못함: {}", e.getClass().getSimpleName());
    ErrorCode code = ErrorCode.VERSION_CONFLICT;
    return ResponseEntity.status(code.status()).body(problem(code, code.status(), null));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ProblemDetail> handleUnexpected(Exception e) {
    String timeout = dbTimeoutState(e);
    if (timeout != null) {
      return tryAgain(timeout);
    }
    logUnexpected(e);
    ErrorCode code = ErrorCode.INTERNAL_ERROR;
    return ResponseEntity.status(code.status()).body(problem(code, code.status(), null));
  }

  /** {@code TRY_AGAIN}이 알려 주는 다시 시도까지의 시간. 잠금을 붙잡은 트랜잭션은 보통 바로 끝나므로 짧게 둔다. */
  static final Duration TRY_AGAIN_AFTER = Duration.ofSeconds(1);

  /** 잠금 대기 제한(lock_not_available). */
  static final String LOCK_TIMEOUT = "55P03";

  /** 문장 실행 제한(query_canceled. statement_timeout으로 취소된 문장). */
  static final String STATEMENT_TIMEOUT = "57014";

  /**
   * DB 잠금 대기·실행 시간 제한에 걸렸다(#570, {@code DbTimeouts}). 다른 요청이 같은 호실을 오래 잠근 것이라 서버 결함이 아니고, 트랜잭션은 통째로
   * 되돌아가 행동 기록·멱등 키도 남지 않는다. 그래서 {@code 503 TRY_AGAIN}과 {@code Retry-After}로 다시 시도하게 한다. 로그에는 어느
   * 제한인지만 남기고 SQL·바인딩 값은 남기지 않는다(#125와 같음).
   */
  private static ResponseEntity<ProblemDetail> tryAgain(String sqlState) {
    log.warn(LOCK_TIMEOUT.equals(sqlState) ? "DB_LOCK_TIMEOUT" : "DB_STATEMENT_TIMEOUT");
    ErrorCode code = ErrorCode.TRY_AGAIN;
    return ResponseEntity.status(code.status())
        .header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds(TRY_AGAIN_AFTER)))
        .body(problem(code, code.status(), null));
  }

  /**
   * 원인 사슬에서 잠금 대기·실행 시간 제한의 SQLState를 찾는다. 예외 클래스는 경로마다 다르게 감싸져서(Spring 번역의 {@code
   * CannotAcquireLockException}·{@code QueryTimeoutException}, {@code EntityManager}의 Hibernate
   * {@code LockTimeoutException} 등) 클래스가 아니라 SQLState로 고른다. 없으면 null.
   */
  static String dbTimeoutState(Throwable error) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {
      if (cause instanceof SQLException sql) {
        String state = sql.getSQLState();
        if (LOCK_TIMEOUT.equals(state) || STATEMENT_TIMEOUT.equals(state)) {
          return state;
        }
      }
    }
    return null;
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<Map<String, String>> errors =
        e.getBindingResult().getFieldErrors().stream()
            .map(f ->
                Map.of(
                    "field",
                    f.getField(),
                    "message",
                    f.getDefaultMessage() == null ? "" : f.getDefaultMessage()))
            .toList();
    ProblemDetail body = problem(ErrorCode.VALIDATION_FAILED, status, errors);
    return super.handleExceptionInternal(e, body, headers, status, request);
  }

  /**
   * Spring이 직접 처리하는 예외(깨진 JSON, 없는 주소, 허용 안 된 메서드 등)도 {@code code}를 넣는다. 상태는 Spring이 정한 값을 그대로 두고,
   * 코드는 상태로 정한다(명세 4-10).
   */
  @Override
  protected ResponseEntity<Object> handleExceptionInternal(
      Exception e, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    if (status.is5xxServerError()) {
      logUnexpected(e);
    }
    ProblemDetail problem = problem(codeFor(status), status, null);
    return super.handleExceptionInternal(e, problem, headers, status, request);
  }

  private static void logUnexpected(Exception e) {
    if (hasDataIntegrityViolation(e)) {
      log.error("DB_CONSTRAINT_ERROR");
    } else {
      log.error("처리하지 못한 예외", e);
    }
  }

  private static boolean hasDataIntegrityViolation(Throwable error) {
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {
      if (cause instanceof DataIntegrityViolationException) {
        return true;
      }
    }
    return false;
  }

  static ErrorCode codeFor(HttpStatusCode status) {
    if (status.is5xxServerError()) {
      return ErrorCode.INTERNAL_ERROR;
    }
    return switch (status.value()) {
      case 400 -> ErrorCode.VALIDATION_FAILED;
      case 404 -> ErrorCode.NOT_FOUND;
      default -> ErrorCode.UNSUPPORTED_REQUEST;
    };
  }

  private static ProblemDetail problem(
      ErrorCode code, HttpStatusCode status, List<Map<String, String>> errors) {
    ProblemDetail body = ProblemDetail.forStatus(status);
    body.setProperty("code", code.name());
    body.setDetail(code.message());
    if (errors != null) {
      body.setProperty("errors", errors);
    }
    return body;
  }
}
