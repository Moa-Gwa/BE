package com.moagwa.notification;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.SendResponse;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionDefinition;
import org.springframework.transaction.support.DefaultTransactionStatus;

/**
 * 푸시 요청 이벤트 수신 검증. 활성 트랜잭션이 없어 AFTER_COMMIT 시점이 없는 발행에서도
 * {@link PushSender}가 이벤트를 받아 발송하는지, 트랜잭션 안의 발행은 커밋까지 미루는지 확인함.
 */
class PushSenderEventListenerTest {

    private final FirebaseMessaging messaging = mock(FirebaseMessaging.class);
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private AnnotationConfigApplicationContext context;

    @BeforeEach
    void setUp() throws Exception {
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(String.class)))
                .thenReturn(List.of("fcm-token"));
        BatchResponse response = mock(BatchResponse.class);
        SendResponse sent = mock(SendResponse.class);
        when(sent.isSuccessful()).thenReturn(true);
        when(response.getResponses()).thenReturn(List.of(sent));
        when(response.getSuccessCount()).thenReturn(1);
        when(response.getFailureCount()).thenReturn(0);
        when(messaging.sendEach(anyList())).thenReturn(response);

        context = new AnnotationConfigApplicationContext();
        context.registerBean(FirebaseMessaging.class, () -> messaging);
        context.registerBean(NamedParameterJdbcTemplate.class, () -> jdbc);
        context.registerBean(TestTransactionManager.class, TestTransactionManager::new);
        context.register(TransactionConfig.class, PushSender.class);
        context.refresh();
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void 트랜잭션_밖에서_발행한_성적_알림도_발송한다() throws Exception {
        // PortalGradeSync는 트랜잭션 없이 JdbcTemplate으로 저장한 뒤 PushGradeAlertNotifier로 PushRequested를 발행함
        context.publishEvent(new PushRequested(List.of(7L), "모아과 성적 알림",
                "성적이 공개됐어요. 1과목 성적을 확인해 보세요.", "/my"));

        verify(messaging).sendEach(anyList());
    }

    @Test
    void 트랜잭션_안에서_발행한_알림은_커밋_전에는_발송하지_않는다() throws Exception {
        PlatformTransactionManager tx = context.getBean(PlatformTransactionManager.class);
        TransactionStatus status = tx.getTransaction(new DefaultTransactionDefinition());

        context.publishEvent(new PushRequested(List.of(7L), "새 공지", "공지 내용", "/notices/manual/1"));
        verify(messaging, never()).sendEach(anyList());

        tx.commit(status);

        verify(messaging).sendEach(anyList());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TransactionConfig {
    }

    /** 커밋 시점의 AFTER_COMMIT 리스너 실행만 확인하는 트랜잭션 매니저 */
    static class TestTransactionManager extends AbstractPlatformTransactionManager {

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
