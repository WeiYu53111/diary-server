"""Administer Android devices in the current Docker Compose deployment."""
import argparse
import hashlib
import re
import secrets
import subprocess


def sql(statement):
    return subprocess.check_output([
        'docker', 'compose', 'exec', '-T', 'mysql', 'sh', '-ec',
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" -BN "$MYSQL_DATABASE"'
    ], input=statement, text=True).strip()


def main():
    parser = argparse.ArgumentParser(description='Android 设备授权')
    commands = parser.add_subparsers(dest='action', required=True)
    commands.add_parser('pair')
    commands.add_parser('list')
    commands.add_parser('revoke').add_argument('id', type=int)
    args = parser.parse_args()
    owner = subprocess.check_output(['docker','compose','exec','-T','diary-server',
                                     'printenv','ANDROID_APPID'], text=True).strip()
    if not re.fullmatch('[A-Za-z0-9_-]{1,64}', owner) or owner in ('your_android_app_id_here','local-only'):
        parser.error('请先配置有效的 ANDROID_APPID，已有账号保留原值')
    if args.action == 'pair':
        code = secrets.token_hex(16)
        digest = hashlib.sha256(code.encode()).hexdigest()
        device = sql(f"""INSERT INTO android_device(owner,code_hash,code_until)
            VALUES ('{owner}',UNHEX('{digest}'),UTC_TIMESTAMP()+INTERVAL 10 MINUTE);
            SELECT LAST_INSERT_ID();""")
        print(f'设备 {device}，一次性配对码（10 分钟有效）')
        print(code)
    elif args.action == 'list':
        print('设备编号 / 状态 / 到期时间 (UTC)')
        print(sql(f"""SELECT id, CASE WHEN revoked_at IS NOT NULL THEN '已撤销'
            WHEN COALESCE(valid_until,code_until)<=UTC_TIMESTAMP() THEN '已过期'
            WHEN token_hash IS NULL THEN '待配对' ELSE '已授权' END,
            COALESCE(valid_until,code_until) FROM android_device WHERE owner='{owner}' ORDER BY id"""))
    else:
        count = sql(f"""UPDATE android_device SET revoked_at=UTC_TIMESTAMP(),code_hash=NULL,token_hash=NULL
            WHERE owner='{owner}' AND id={args.id} AND revoked_at IS NULL; SELECT ROW_COUNT();""")
        if count != '1':
            parser.error('设备不存在或已撤销')
        print('已撤销设备', args.id)


if __name__ == '__main__':
    main()
