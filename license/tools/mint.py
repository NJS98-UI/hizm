#!/usr/bin/env python3
"""mint.py —— 发放激活码

用法：
  python3 mint.py week  --note "张三"
  python3 mint.py month --note "张三"
  python3 mint.py year  --days 365 --note "张三"
  python3 mint.py perm  --note "李四"

环境变量：
  SEAGULL_ADMIN_TOKEN  管理端 Bearer 令牌（或 --token 参数）
  SEAGULL_LIC_URL      服务器地址（或 --url 参数）

发放成功后自动追加到 ../ledger/codes.csv。
绝不打印 token。
"""

import argparse
import csv
import json
import os
import secrets
import sys
import urllib.request
import urllib.error

# Base32 字母表（剔除 0/1/I/L/O/U）
BASE32_ALPHABET = '23456789ABCDEFGHJKMNPQRSTVWXYZ'


def generate_code():
    """生成 12 位 Base32 随机码"""
    return ''.join(secrets.choice(BASE32_ALPHABET) for _ in range(12))


def format_code(code):
    """格式化为 XXXX-XXXX-XXXX"""
    return f'{code[:4]}-{code[4:8]}-{code[8:]}'


def post_json(url, data, token):
    """POST JSON 请求"""
    body = json.dumps(data).encode('utf-8')
    req = urllib.request.Request(
        url,
        data=body,
        headers={
            'Content-Type': 'application/json',
            'Authorization': f'Bearer {token}'
        },
        method='POST'
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.loads(resp.read().decode('utf-8'))
    except urllib.error.HTTPError as e:
        err_body = e.read().decode('utf-8', errors='replace')
        print(f'HTTP {e.code}: {err_body}', file=sys.stderr)
        sys.exit(1)
    except urllib.error.URLError as e:
        print(f'网络错误: {e.reason}', file=sys.stderr)
        sys.exit(1)


def append_ledger(ledger_path, code, kind, days, note):
    """追加到 codes.csv"""
    os.makedirs(os.path.dirname(ledger_path), exist_ok=True)

    file_exists = os.path.exists(ledger_path)
    with open(ledger_path, 'a', newline='', encoding='utf-8') as f:
        writer = csv.writer(f)
        if not file_exists:
            writer.writerow(['code', 'kind', 'days', 'note'])
        writer.writerow([format_code(code), kind, days or '', note or ''])


def main():
    parser = argparse.ArgumentParser(description='发放激活码')
    subparsers = parser.add_subparsers(dest='kind', required=True)

    # 四个档位：天数缺省值必须与 Worker 的 daysFor() 一致
    for kind, days, help_text in (
            ('week', 7, '发放七天码'),
            ('month', 30, '发放月码'),
            ('year', 365, '发放年码')):
        p = subparsers.add_parser(kind, help=help_text)
        p.add_argument('--days', type=int, default=days, help=f'有效天数（默认 {days}）')
        p.add_argument('--note', default='', help='备注（如用户名）')
        p.add_argument('--token', default=None, help='管理令牌（或设 SEAGULL_ADMIN_TOKEN）')
        p.add_argument('--url', default=None, help='服务器地址（或设 SEAGULL_LIC_URL）')

    # perm 子命令
    perm_parser = subparsers.add_parser('perm', help='发放永久码')
    perm_parser.add_argument('--note', default='', help='备注（如用户名）')
    perm_parser.add_argument('--token', default=None, help='管理令牌（或设 SEAGULL_ADMIN_TOKEN）')
    perm_parser.add_argument('--url', default=None, help='服务器地址（或设 SEAGULL_LIC_URL）')

    args = parser.parse_args()

    # 获取 token（绝不打印）
    token = args.token or os.environ.get('SEAGULL_ADMIN_TOKEN')
    if not token:
        print('错误：未提供管理令牌。设 SEAGULL_ADMIN_TOKEN 或用 --token 参数。', file=sys.stderr)
        sys.exit(1)

    # 获取服务器地址
    url = args.url or os.environ.get('SEAGULL_LIC_URL')
    if not url:
        print('错误：未提供服务器地址。设 SEAGULL_LIC_URL 或用 --url 参数。', file=sys.stderr)
        sys.exit(1)

    url = url.rstrip('/')

    # 生成码
    code = generate_code()
    days = None if args.kind == 'perm' else getattr(args, 'days', None)
    note = args.note

    # 调用服务端发放
    payload = {'kind': args.kind, 'note': note}
    if days:
        payload['days'] = days

    result = post_json(f'{url}/api/admin/issue', payload, token)

    if not result.get('ok'):
        print(f'发放失败: {result.get("err")} - {result.get("msg")}', file=sys.stderr)
        sys.exit(1)

    server_code = result['data']['code']
    print(f'发放成功：{server_code}（{args.kind}，{days or "永久"}天）')

    # 追加到 ledger
    script_dir = os.path.dirname(os.path.abspath(__file__))
    ledger_path = os.path.join(script_dir, '..', 'ledger', 'codes.csv')
    append_ledger(ledger_path, code, args.kind, days, note)
    print(f'已记录到 {ledger_path}')


if __name__ == '__main__':
    main()
