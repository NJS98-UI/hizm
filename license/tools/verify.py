#!/usr/bin/env python3
"""verify.py —— 离线校验应急码

用法：
  python3 verify.py "EMG1.PAYLOAD_B32.SIG_B32"

功能：
  1. 拆分 payload 和签名
  2. 校验 base32 格式
  3. 用 keys/emg-spki.b64 公钥验签
  4. 检查 payload 字段（fp/exp）
  5. 输出人类可读结论

依赖：openssl 命令行工具、keys/emg-spki.b64 公钥文件。
"""

import argparse
import base64
import hashlib
import os
import subprocess
import sys
import tempfile
import time


def base32_decode_nopad(data):
    """base32 解码（无填充）"""
    # 补齐填充
    padding = (8 - len(data) % 8) % 8
    return base64.b32decode(data.upper() + '=' * padding)


def parse_emg_code(emg_code):
    """解析应急码，返回 (payload_bytes, sig_der)"""
    parts = emg_code.split('.')
    if len(parts) != 3:
        raise ValueError(f'格式错误：期望 EMG1.<payload>.<sig>，实际有 {len(parts)} 段')

    if parts[0] != 'EMG1':
        raise ValueError(f'版本错误：期望 EMG1，实际 {parts[0]}')

    try:
        payload_bytes = base32_decode_nopad(parts[1])
    except Exception as e:
        raise ValueError(f'payload base32 解码失败: {e}')

    try:
        sig_der = base32_decode_nopad(parts[2])
    except Exception as e:
        raise ValueError(f'signature base32 解码失败: {e}')

    return payload_bytes, sig_der


def parse_payload(payload_bytes):
    """解析 payload 字段"""
    payload_str = payload_bytes.decode('utf-8')
    parts = payload_str.split('|')

    if len(parts) != 5:
        raise ValueError(f'payload 格式错误：期望 5 段，实际 {len(parts)} 段')

    header, emg_id, kind, fp, exp = parts

    if header != 'SEAGULL-EMG.v1':
        raise ValueError(f'payload 头部错误：期望 SEAGULL-EMG.v1，实际 {header}')

    valid_kinds = ['unbound72', 'boundTemp', 'boundPerm']
    if kind not in valid_kinds:
        raise ValueError(f'kind 错误：期望 {valid_kinds}，实际 {kind}')

    try:
        exp_epoch = int(exp)
    except ValueError:
        raise ValueError(f'exp 格式错误：期望整数，实际 {exp}')

    return {
        'emg_id': emg_id,
        'kind': kind,
        'fp': fp if fp != '-' else None,
        'exp': exp_epoch
    }


def verify_signature(pub_key_path, payload_bytes, sig_der):
    """用公钥验签"""
    # 读取公钥（base64 SPKI）
    with open(pub_key_path, 'r') as f:
        pub_key_b64 = f.read().strip()

    # 解码为 DER
    pub_key_der = base64.b64decode(pub_key_b64)

    # 写入临时文件
    with tempfile.NamedTemporaryFile(delete=False, suffix='.der') as tmp:
        tmp.write(pub_key_der)
        pub_key_tmp = tmp.name

    try:
        # 用 openssl 验签
        proc = subprocess.run(
            ['openssl', 'dgst', '-sha256', '-verify', pub_key_tmp, '-signature', '/dev/stdin'],
            input=sig_der,
            capture_output=True,
            env={**os.environ, 'PAYLOAD': payload_bytes.decode('utf-8')}
        )

        # openssl dgst -verify 需要从文件读 payload，换个方式
        with tempfile.NamedTemporaryFile(delete=False, suffix='.payload') as pf:
            pf.write(payload_bytes)
            payload_tmp = pf.name

        try:
            proc = subprocess.run(
                ['openssl', 'dgst', '-sha256', '-verify', pub_key_tmp, '-signature', '/dev/stdin', payload_tmp],
                input=sig_der,
                capture_output=True
            )

            output = proc.stdout.decode() + proc.stderr.decode()
            return 'Verified OK' in output, output
        finally:
            os.unlink(payload_tmp)
    finally:
        os.unlink(pub_key_tmp)


def main():
    parser = argparse.ArgumentParser(description='离线校验应急码')
    parser.add_argument('code', help='应急码（EMG1.xxx.xxx）')
    parser.add_argument('--check-fp', default=None, help='校验设备指纹（可选）')

    args = parser.parse_args()

    # 查找公钥
    script_dir = os.path.dirname(os.path.abspath(__file__))
    pub_key_path = os.path.join(script_dir, '..', 'keys', 'emg-spki.b64')

    if not os.path.exists(pub_key_path):
        print(f'错误：公钥文件不存在 {pub_key_path}', file=sys.stderr)
        print('请先运行 tools/gen-keys.sh 生成密钥对。', file=sys.stderr)
        sys.exit(1)

    print('==> 解析应急码...')

    try:
        payload_bytes, sig_der = parse_emg_code(args.code)
    except ValueError as e:
        print(f'错误：{e}', file=sys.stderr)
        sys.exit(1)

    print(f'    payload 长度: {len(payload_bytes)} 字节')
    print(f'    signature 长度: {len(sig_der)} 字节')

    print()
    print('==> 解析 payload...')

    try:
        fields = parse_payload(payload_bytes)
    except ValueError as e:
        print(f'错误：{e}', file=sys.stderr)
        sys.exit(1)

    print(f'    应急码 ID: {fields["emg_id"]}')
    print(f'    类型: {fields["kind"]}')
    print(f'    绑定指纹: {fields["fp"] or "无（未绑定）"}')
    if fields['exp'] > 0:
        exp_time = time.strftime('%Y-%m-%d %H:%M:%S', time.localtime(fields['exp']))
        print(f'    到期时间: {exp_time} (epoch {fields["exp"]})')
    else:
        print(f'    到期时间: 永久')

    print()
    print('==> 验签...')

    valid, output = verify_signature(pub_key_path, payload_bytes, sig_der)

    if valid:
        print('    ✓ 签名验证通过')
    else:
        print('    ✗ 签名验证失败', file=sys.stderr)
        print(f'    openssl 输出: {output}', file=sys.stderr)
        sys.exit(1)

    # 检查指纹（如果指定）
    if args.check_fp:
        print()
        print('==> 校验设备指纹...')
        if fields['fp'] is None:
            print(f'    ✓ 应急码未绑定指纹，允许任意设备使用')
        elif fields['fp'] == args.check_fp:
            print(f'    ✓ 指纹匹配')
        else:
            print(f'    ✗ 指纹不匹配（期望 {fields["fp"]}，实际 {args.check_fp}）', file=sys.stderr)
            sys.exit(1)

    # 检查有效期
    if fields['exp'] > 0:
        print()
        print('==> 检查有效期...')
        now = int(time.time())
        if fields['exp'] < now:
            print(f'    ✗ 应急码已过期（到期 {fields["exp"]}，当前 {now}）', file=sys.stderr)
            sys.exit(1)
        else:
            remaining_hours = (fields['exp'] - now) / 3600
            print(f'    ✓ 应急码有效（剩余 {remaining_hours:.1f} 小时）')

    print()
    print('========================================')
    print('结论：应急码有效，可以使用')
    print('========================================')


if __name__ == '__main__':
    main()
