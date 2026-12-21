# 安全策略

## 报告安全漏洞

如果你在 KtMusic 中发现了安全漏洞（例如凭据泄露、WebView 注入、本地存储安全问题等），请**不要**直接在公开 Issue 中披露细节。

请通过 GitHub Security Advisories（仓库页面 `Security -> Advisories -> Report a vulnerability`）私下报告。

## 维护者自查清单

- 签名密钥（`.jks` / `.keystore`）仅保存在本地或 GitHub Actions Encrypted Secrets 中，绝不入库。
- 提交代码前检查是否误包含个人 Cookie、Token 或调试日志中的敏感字段。
