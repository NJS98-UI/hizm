#!/usr/bin/env python3
"""export.py —— 导出全量 CSV 审计快照

用法：
  python3 export.py

输出：
  ../ledger/devices-YYYYMMDD.csv
  ../ledger/codes-YYYYMMDD.csv

环境变量：
  SEAGULL_ADMIN_TOKEN  管理端 Bearer 令牌（或 --token 参数）
  SEAGULL_LIC_URL      服务器地址（或 --url 参数）

建议的 cron/Actions 化写法（不要动 .github）：
  # 每天凌晨 3 点导出
  0 3 * * * cd /path/to/license && python3 tools/export.py

  # GitHub Actions（.github/workflows/export.yml）
  name: License Export
  on:
    schedule:
      - cron: '0 3 * * *'
  jobs:
    export:
      runs-on: ubuntu-latest
      steps:
        - uses: actions/checkout@v4
        - name: Export
          env:
            SEAGULL_ADMIN_TOKEN: ${{ secrets.ADMIN_TOKEN }}
            SEAGULL_LIC_URL: ${{ secrets.LIC_URL }}
          run: python3 license/tools/export.py
        - name: Commit
          run: |
            git config user.name "github-actions"
            git config user.email "actions@github.com"
            git add license/ledger/
            git diff --staged --quiet || git commit -m "chore: daily license export"
            git push
"""

import argparse
import json
import os
import sys
import time
import urllib.request
import urllib.error


def get_csv(url, token, output_path):
    """从服务器下载 CSV"""
    req = urllib.request.Request(
        f'{url}/api/admin/export',
        headers={
            'Authorization': f'Bearer {token}'
        },
        method='POST'
    )

    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            csv_content = resp.read().decode('utf-8')

        with open(output_path, 'w', encoding='utf-8') as f:
            f.write(csv_content)

        return csv_content
    except urllib.error.HTTPError as e:
        err_body = e.read().decode('utf-8', errors='replace')
        print(f'HTTP {e.code}: {err_body}', file=sys.stderr)
        sys.exit(1)
    except urllib.error.URLError as e:
        print(f'网络错误: {e.reason}', file=sys.stderr)
        sys.exit(1)


def split_csv(csv_content, devices_path, codes_path):
    """拆分 CSV 为设备和码两个文件"""
    lines = csv_content.split('\n')

    # 找到设备部分和码部分的分隔
    devices_lines = []
    codes_lines = []
    in_codes = False

    for line in lines:
        if line.startswith('code,kind,status'):
            in_codes = True
            continue
        if in_codes:
            if line.strip():
                codes_lines.append(line)
        else:
            if line.strip():
                devices_lines.append(line)

    # 写入设备 CSV
    with open(devices_path, 'w', encoding='utf-8') as f:
        f.write('\n'.join(devices_lines))

    # 写入码 CSV
    with open(codes_path, 'w', encoding='utf-8') as f:
        f.write('\n'.join(codes_lines))


def main():
    parser = argparse.ArgumentParser(description='导出全量 CSV 审计快照')
    parser.add_argument('--token', default=None, help='管理令牌（或设 SEAGULL_ADMIN_TOKEN）')
    parser.add_argument('--url', default=None, help='服务器地址（或设 SEAGULL_LIC_URL）')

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

    # 生成日期戳
    date_str = time.strftime('%Y%m%d')

    # 输出路径
    script_dir = os.path.dirname(os.path.abspath(__file__))
    ledger_dir = os.path.join(script_dir, '..', 'ledger')
    os.makedirs(ledger_dir, exist_ok=True)

    devices_path = os.path.join(ledger_dir, f'devices-{date_str}.csv')
    codes_path = os.path.join(ledger_dir, f'codes-{date_str}.csv')

    print(f'==> 从 {url} 导出...')
    csv_content = get_csv(url, token, os.path.join(ledger_dir, f'export-{date_str}.csv'))

    print(f'==> 拆分到:')
    print(f'    {devices_path}')
    print(f'    {codes_path}')
    split_csv(csv_content, devices_path, codes_path)

    # 删除原始合并文件
    os.unlink(os.path.join(ledger_dir, f'export-{date_str}.csv'))

    print()
    print(f'导出完成：{date_str}')
    print()
    print('建议的 cron 写法（每天凌晨 3 点）：')
    print(f'  0 3 * * * cd {os.path.dirname(script_dir)} && python3 tools/export.py')


if __name__ == '__main__':
    main()
