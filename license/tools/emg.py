#!/usr/bin/env python3
"""emg.py —— 生成离线应急码

用法：
  python3 emg.py --kind unbound72 --hours 72
  python3 emg.py --kind boundTemp --fp ABCD1234 --hours 168
  python3 emg.py --kind boundPerm --fp ABCD1234

输出：EMG1.<payloadB32>.<sigB32>

依赖：openssl 命令行工具、keys/emg.pem 私钥文件。
绝不打印 token 或私钥。
"""

import argparse
import base64
import hashlib
import json
import os
import secrets
import subprocess
import sys
import time
import urllib.request
import urllib.error

# Base32 字母表（RFC 4648，剔除 0/1/I/L/O/U 用于激活码，但应急码 payload 用标准 base32）
BASE32_ALPHABET = '23456789ABCDEFGHJKMNPQRSTVWXYZ'


def generate_emg_id():
    """生成应急码 ID（16 位随机 hex）"""
    return secrets.token_hex(8)


def base32_encode_nopad(data):
    """base32 编码，无填充，大写（RFC 4648）"""
    if isinstance(data, str):
        data = data.encode('utf-8')
    return base64.b32encode(data).rstrip(b'=').decode('ascii')


def check_key_permissions(key_path):
    """检查私钥文件权限不是全局可读"""
    stat = os.stat(key_path)
    mode = stat.st_mode
    # 检查 other read 权限（o+r）
    if mode & 0o004:
        print(f'错误：{key_path} 权限过于宽松（全局可读）。请运行：chmod 600 {key_path}', file=sys.stderr)
        sys.exit(1)


def sign_payload(key_path, payload_bytes):
    """用 openssl 签名（ECDSA P-256 SHA-256），返回 DER 格式签名"""
    proc = subprocess.run(
        ['openssl', 'dgst', '-sha256', '-sign', key_path],
        input=payload_bytes,
        capture_output=True
    )
    if proc.returncode != 0:
        print(f'签名失败: {proc.stderr.decode()}', file=sys.stderr)
        sys.exit(1)
    return proc.stdout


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


def main():
    parser = argparse.ArgumentParser(description='生成离线应急码')
    parser.add_argument('--kind', required=True,
                        choices=['unbound72', 'boundTemp', 'boundPerm'],
                        help='应急码类型')
    parser.add_argument('--fp', default=None, help='绑定设备指纹（boundTemp/boundPerm 必填）')
    parser.add_argument('--hours', type=int, default=None, help='有效小时数（unbound72 默认 72）')
    parser.add_argument('--token', default=None, help='管理令牌（或设 SEAGULL_ADMIN_TOKEN）')
    parser.add_argument('--url', default=None, help='服务器地址（或设 SEAGULL_LIC_URL）')

    args = parser.parse_args()

    # 校验参数
    if args.kind in ('boundTemp', 'boundPerm') and not args.fp:
        print(f'错误：{args.kind} 类型必须指定 --fp', file=sys.stderr)
        sys.exit(1)

    # 确定有效期
    if args.kind == 'unbound72':
        hours = args.hours or 72
    elif args.kind == 'boundTemp':
        hours = args.hours or 168  # 默认 7 天
    else:  # boundPerm
        hours = 0  # 永久

    # 生成 emgId
    emg_id = generate_emg_id()

    # 计算到期时间
    exp_epoch = int(time.time()) + hours * 3600 if hours > 0 else 0

    # 构造 payload
    fp_field = args.fp or '-'
    payload_str = f'SEAGULL-EMG.v1|{emg_id}|{args.kind}|{fp_field}|{exp_epoch}'
    payload_bytes = payload_str.encode('utf-8')

    # 查找私钥
    script_dir = os.path.dirname(os.path.abspath(__file__))
    key_path = os.path.join(script_dir, '..', 'keys', 'emg.pem')

    if not os.path.exists(key_path):
        print(f'错误：私钥文件不存在 {key_path}', file=sys.stderr)
        print('请先运行 tools/gen-keys.sh 生成密钥对。', file=sys.stderr)
        sys.exit(1)

    # 检查私钥权限
    check_key_permissions(key_path)

    # 签名
    sig_der = sign_payload(key_path, payload_bytes)

    # 编码
    payload_b32 = base32_encode_nopad(payload_bytes)
    sig_b32 = base32_encode_nopad(sig_der)

    # 输出应急码
    emg_code = f'EMG1.{payload_b32}.{sig_b32}'
    print(f'应急码 ID: {emg_id}')
    print(f'类型: {args.kind}')
    if args.fp:
        print(f'绑定指纹: {args.fp}')
    print(f'有效期: {hours} 小时' if hours > 0 else '有效期: 永久')
    print(f'到期时间: {exp_epoch}' if exp_epoch > 0 else '到期时间: 无')
    print()
    print('应急码（粘贴输入）：')
    print(emg_code)

    # 登记到服务器（如果提供了 token 和 url）
    token = args.token or os.environ.get('SEAGULL_ADMIN_TOKEN')
    server_url = args.url or os.environ.get('SEAGULL_LIC_URL')

    if token and server_url:
        server_url = server_url.rstrip('/')
        payload_hash = hashlib.sha256(payload_bytes).hexdigest()

        record_data = {
            'emgId': emg_id,
            'hash': payload_hash,
            'kind': args.kind,
            'fp': args.fp,
            'exp': exp_epoch
        }

        result = post_json(f'{server_url}/api/admin/emg.record', record_data, token)

        if result.get('ok'):
            print()
            print(f'已登记到服务器（emgId: {emg_id}）')
        else:
            print(f'登记失败: {result.get("err")} - {result.get("msg")}', file=sys.stderr)
    else:
        print()
        print('提示：未提供管理令牌/服务器地址，跳过登记。')
        print('稍后可手动调用 /api/admin/emg.record 登记。')


if __name__ == '__main__':
    main()
