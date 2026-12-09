package com.sigma.shared.security;

import com.sigma.shared.db.PlatformDb;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 어디에도 쓰이지 않게 된 로그인 계정 탈퇴 처리.
 *
 * <p>다른 학원 소속·보호자·학생·운영자·학원 소유자 여부는 RLS 밖에서 봐야 하므로 {@link PlatformDb}로 확인한다. 탈퇴한 계정은 로그인할 수 없고,
 * 아이디·이메일·연락처를 비워 다시 쓸 수 있게 한다. 이름과 행은 감사 기록을 위해 남긴다.
 */
@Component
public class AccountWithdrawal {

  private final PlatformDb db;

  AccountWithdrawal(PlatformDb db) {
    this.db = db;
  }

  /** 현재 트랜잭션이 커밋된 뒤에 처리한다 (같은 트랜잭션에서 지운 소속이 보여야 하므로) */
  public void withdrawIfUnusedAfterCommit(UUID userId) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      withdrawIfUnused(userId);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            withdrawIfUnused(userId);
          }
        });
  }

  /** 쓰이지 않는 계정이면 탈퇴 처리하고 true */
  public boolean withdrawIfUnused(UUID userId) {
    boolean withdrawn =
        db.jdbc()
                .sql(
                    """
                update user_account set status = 'WITHDRAWN', login_id = null, email = null, password_hash = null,
                       phone_enc = null, phone_hash = null, mfa_enabled = false, mfa_secret_enc = null, updated_at = now()
                 where id = ?
                   and not exists (select 1 from tenant_member where user_id = ?)
                   and not exists (select 1 from platform_operator where user_id = ?)
                   and not exists (select 1 from guardian where user_id = ?)
                   and not exists (select 1 from student where user_id = ?)
                   and not exists (select 1 from tenant where owner_user_id = ?)
                """)
                .params(userId, userId, userId, userId, userId, userId)
                .update()
            > 0;
    if (withdrawn) {
      // 탈퇴한 계정의 간편 로그인 연결도 지워, 같은 네이버 계정을 다른 아이디에 다시 연결할 수 있게 한다
      db.jdbc().sql("delete from user_social_account where user_id = ?").params(userId).update();
    }
    return withdrawn;
  }
}
