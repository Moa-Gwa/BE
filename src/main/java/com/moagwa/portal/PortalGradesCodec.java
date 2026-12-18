package com.moagwa.portal;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 성적 목록과 성적 지문의 저장 형식 변환. DB 컬럼에 넣을 문자열과 다시 읽은 값 사이의 변환만 담당(SRP).
 *
 * <p>성적과 지문은 포털 계정과 같은 키로 암호화해 저장(DB 조회, 덤프, 백업만으로는 성적을 볼 수 없게 함).
 * 지문도 암호화하는 이유: 평문 SHA-256이면 과목 목록을 아는 사람이 성적 조합을 대입해 알아낼 수 있음.
 * 암호화 전에 저장된 평문 값도 읽고, 다음 확인 때 암호화 값으로 바꿈({@link #sealed}).
 * 목록 정렬 순서는 학기, 과목번호 기준 고정.
 */
@Component
public class PortalGradesCodec {

    private static final Comparator<PortalGrades.Grade> ORDER = Comparator
            .comparing((PortalGrades.Grade grade) -> nullSafe(grade.term()))
            .thenComparing(grade -> nullSafe(grade.courseCode()))
            .thenComparing(grade -> nullSafe(grade.courseName()))
            .thenComparing(grade -> nullSafe(grade.section()));

    /** {@link AesGcmSecretEncryptor} 저장 형식의 접두어 */
    private static final String SEALED_PREFIX = "v1:";

    private final ObjectMapper json;
    private final SecretEncryptor encryptor;

    PortalGradesCodec(ObjectMapper json, SecretEncryptor encryptor) {
        this.json = json;
        this.encryptor = encryptor;
    }

    public String encode(List<PortalGrades.Grade> items) {
        try {
            return encryptor.encrypt(json.writeValueAsString(items.stream().sorted(ORDER).toList()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("성적을 저장 형식으로 바꾸지 못했습니다.", e);
        }
    }

    /** 저장값이 없거나 깨졌으면 빈 목록. 저장 형식 오류로 알림이 멈추지 않게 함 */
    public List<PortalGrades.Grade> decode(String stored) {
        String plain = open(stored);
        if (plain == null || plain.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(plain,
                    json.getTypeFactory().constructCollectionType(List.class, PortalGrades.Grade.class));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return List.of();
        }
    }

    /** 성적 지문 암호화. 같은 성적인지는 복호화한 값끼리 비교 */
    public String sealFingerprint(String fingerprint) {
        return fingerprint == null ? null : encryptor.encrypt(fingerprint);
    }

    /** 저장된 지문. 복호화하지 못하면(키 변경, 손상) null이라 기준점부터 다시 잡음(알림 없음) */
    public String openFingerprint(String stored) {
        return open(stored);
    }

    /** 암호화해 저장된 값인지. 없는 값은 바꿀 것이 없으므로 true */
    public boolean sealed(String stored) {
        return stored == null || stored.startsWith(SEALED_PREFIX);
    }

    private String open(String stored) {
        if (stored == null || !stored.startsWith(SEALED_PREFIX)) {
            return stored;
        }
        try {
            return encryptor.decrypt(stored);
        } catch (PortalCryptoException e) {
            return null;
        }
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }
}
