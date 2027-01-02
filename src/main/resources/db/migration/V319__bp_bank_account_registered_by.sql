-- V319（#1630）: 外注先の口座の登録者。登録した本人による承認を断るために使う。
-- この版より前に登録した行と、外注先ポータルからの申請は登録者がNULLで、従来どおり承認できる。
ALTER TABLE t_bp_bank_account
    ADD COLUMN registered_by BIGINT NULL COMMENT '登録した利用者(sys_user.id)。ポータル申請・V319より前の行はNULL' AFTER approval_status;
