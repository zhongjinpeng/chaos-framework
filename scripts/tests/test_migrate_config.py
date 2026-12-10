"""Tests for scripts/migrate-config.py (chaos 1.0.x -> 2.0.0 configuration migration).

Run with: python3 -m unittest discover -s scripts/tests -p 'test_*.py'
"""

from __future__ import annotations

import contextlib
import importlib.util
import io
import sys
import tempfile
import textwrap
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "migrate-config.py"
_SPEC = importlib.util.spec_from_file_location("migrate_config", SCRIPT)
mc = importlib.util.module_from_spec(_SPEC)
sys.modules["migrate_config"] = mc
_SPEC.loader.exec_module(mc)

RULES = mc.RuleSet(mc.load_rules(mc.DEFAULT_MAPPING))


def yaml(text: str) -> str:
    return textwrap.dedent(text).lstrip("\n")


def migrate_yaml(text: str) -> tuple[str, mc.Report]:
    report = mc.Report()
    return mc.migrate_yaml(yaml(text), RULES, report), report


def migrate_properties(text: str) -> tuple[str, mc.Report]:
    report = mc.Report()
    return mc.migrate_properties(yaml(text), RULES, report), report


class MappingFileTest(unittest.TestCase):

    def test_mapping_file_is_loaded_with_every_rule_kind(self):
        kinds = {rule.kind for rule in RULES.rules}
        self.assertEqual({"rename", "remove", "quota-limit", "quota-window", "append"}, kinds)
        self.assertGreater(len(RULES.rules), 150)

    def test_rename_targets_never_point_back_to_an_old_key(self):
        for rule in RULES.rules:
            if rule.kind == "rename":
                self.assertIsNone(RULES.longest_prefix(rule.target), f"{rule.old} -> {rule.target} is still an old key")

    def test_relaxed_binding_forms_match(self):
        self.assertEqual("chaos.web.xss-enabled", RULES.exact("chaos.web.reactive.xssEnabled").target)
        rule, suffix = RULES.longest_prefix("chaos.gateway.jwt.audiences[0]")
        self.assertEqual("spring.security.oauth2.resourceserver.jwt.audiences", rule.target)
        self.assertEqual("[0]", suffix)


class YamlMigrationTest(unittest.TestCase):

    def test_moves_subtree_with_comments_into_existing_spring_tree(self):
        result, report = migrate_yaml("""
            spring:
              application:
                name: api-gateway

            chaos:
              gateway:
                whitelist:
                  - /actuator/health/**
                jwt:
                  jwk-set-uri: http://localhost:9000/oauth2/jwks
                  # aud 默认是 client_id
                  audiences:
                    - chaos-client
            """)
        self.assertEqual(yaml("""
            spring:
              application:
                name: api-gateway
              security:
                oauth2:
                  resourceserver:
                    jwt:
                      jwk-set-uri: http://localhost:9000/oauth2/jwks
                      # aud 默认是 client_id
                      audiences:
                        - chaos-client

            chaos:
              gateway:
                whitelist:
                  - /actuator/health/**
            """), result)
        self.assertEqual([], report.warnings)

    def test_merges_into_existing_target_and_prunes_empty_parents(self):
        result, _ = migrate_yaml("""
            chaos:
              security:
                token:
                  type: jwt
                jwt:
                  revocation-check-enabled: false
              cloud:
                resilience:
                  enabled: true
                  services:
                    order-service:
                      call-timeout: 2s
            """)
        self.assertEqual(yaml("""
            chaos:
              security:
                token:
                  type: jwt
                  jwt:
                    revocation-check-enabled: false
              resilience:
                enabled: true
                services:
                  order-service:
                    call-timeout: 2s
            """), result)

    def test_dotted_keys_and_flat_reactive_keys(self):
        result, _ = migrate_yaml("""
            chaos:
              web.reactive.xss-enabled: false
              web:
                reactive:
                  rate-limit:
                    skip-paths: [/actuator/**]
            """)
        flat = flatten(result)
        self.assertEqual("false", flat["chaos.web.xss-enabled"])
        self.assertEqual("[/actuator/**]", flat["chaos.web.rate-limit.exclude-paths"])
        self.assertNotIn("reactive", result)

    def test_removed_keys_are_dropped_with_a_warning(self):
        result, report = migrate_yaml("""
            chaos:
              process:
                enabled: true
                engine: jdbc
            """)
        self.assertEqual(yaml("""
            chaos:
              process:
                engine: jdbc
            """), result)
        self.assertEqual(1, len(report.warnings))
        self.assertIn("chaos.process.enabled", report.warnings[0])
        self.assertIn("chaos-process-starter", report.warnings[0])

    def test_existing_new_key_wins_and_conflict_is_reported(self):
        result, report = migrate_yaml("""
            chaos:
              tenant:
                servlet-filter:
                  enabled: true
                reactive-filter:
                  enabled: false
            """)
        self.assertEqual(yaml("""
            chaos:
              tenant:
                filter:
                  enabled: true
            """), result)
        self.assertEqual(1, len(report.warnings))
        self.assertIn("chaos.tenant.filter.enabled already set", report.warnings[0])

    def test_rate_limit_quota_pairs_become_one_value(self):
        result, _ = migrate_yaml("""
            chaos:
              authorization:
                rate-limit:
                  sms-send:
                    per-ip:
                      limit: 5
                      window: 30s
                    per-mobile:
                      limit: 3
                  login:
                    per-ip: { limit: 100, window: 1m }
                    global:
                      limit: 0
                      window: 1m
            """)
        self.assertEqual(yaml("""
            chaos:
              authorization:
                rate-limit:
                  sms-send:
                    per-ip: 5/30s
                    per-mobile: 3/1h
                  login:
                    per-ip: 100/1m
                    global: 0
            """), result)

    def test_true_switches_are_appended_to_the_allow_list(self):
        result, report = migrate_yaml("""
            chaos:
              production-safety:
                allowed-unsafe-defaults:
                  - in-memory-rate-limiter
              authorization:
                issuer: http://auth:9000
                production-safety:
                  fail-fast: false
                  allow-generated-jwk: true
                  allow-localhost-issuer: false
            """)
        self.assertEqual(yaml("""
            chaos:
              production-safety:
                allowed-unsafe-defaults:
                  - in-memory-rate-limiter
                  - generated-jwk
                fail-fast: false
              authorization:
                issuer: http://auth:9000
            """), result)
        self.assertEqual([], report.warnings)

    def test_multi_document_files_are_migrated_per_document(self):
        result, _ = migrate_yaml("""
            chaos:
              gateway:
                auth-enabled: true
            ---
            spring:
              config:
                activate:
                  on-profile: opaque
            chaos:
              gateway:
                token:
                  type: opaque
            """)
        self.assertEqual(yaml("""
            chaos:
              security:
                enabled: true
            ---
            spring:
              config:
                activate:
                  on-profile: opaque
            chaos:
              security:
                token:
                  type: opaque
            """), result)

    def test_untouched_documents_are_returned_byte_for_byte(self):
        text = "# comment\nchaos:\n    web:\n        trace-enabled: true   # keep\n\n"
        report = mc.Report()
        self.assertEqual(text, mc.migrate_yaml(text, RULES, report))
        self.assertEqual([], report.changes)

    def test_four_space_indentation_is_kept(self):
        result, _ = migrate_yaml("""
            chaos:
                cloud:
                    resilience:
                        enabled: false
            """)
        self.assertEqual("chaos:\n    resilience:\n        enabled: false\n", result)


class PropertiesMigrationTest(unittest.TestCase):

    def test_renames_quotas_appends_and_removals(self):
        result, report = migrate_properties("""
            # gateway
            chaos.gateway.jwt.audiences[0]=chaos-client
            chaos.gateway.trusted-proxies=10.0.0.0/8
            chaos.authorization.rate-limit.login.per-ip.limit=20
            chaos.authorization.rate-limit.login.per-ip.window=2m
            chaos.authorization.production-safety.allow-noop-client-secret=true
            chaos.authorization.production-safety.allow-generated-jwk=true
            chaos.process.enabled=true
            chaos.web.trace-enabled=true
            """)
        self.assertEqual(yaml("""
            # gateway
            spring.security.oauth2.resourceserver.jwt.audiences[0]=chaos-client
            chaos.web.forwarding.trusted-proxies=10.0.0.0/8
            chaos.authorization.rate-limit.login.per-ip=20/2m
            chaos.production-safety.allowed-unsafe-defaults=noop-client-secret,generated-jwk
            chaos.web.trace-enabled=true
            """), result)
        self.assertEqual(1, len(report.warnings))

    def test_append_merges_into_an_existing_list(self):
        result, _ = migrate_properties("""
            chaos.production-safety.allowed-unsafe-defaults=in-memory-rate-limiter
            chaos.authorization.production-safety.allow-generated-jwk=true
            """)
        self.assertEqual("chaos.production-safety.allowed-unsafe-defaults=in-memory-rate-limiter,generated-jwk\n", result)


class CommandLineTest(unittest.TestCase):

    def test_dry_run_reports_without_writing_and_run_rewrites(self):
        with tempfile.TemporaryDirectory() as tmp:
            config = Path(tmp) / "src/main/resources/application-prod.yml"
            config.parent.mkdir(parents=True)
            original = "chaos:\n  gateway:\n    request-timing-enabled: false\n"
            config.write_text(original, encoding="utf-8")
            ignored = Path(tmp) / "target/classes/application.yml"
            ignored.parent.mkdir(parents=True)
            ignored.write_text(original, encoding="utf-8")

            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                self.assertEqual(0, mc.main(["--dry-run", tmp]))
            self.assertIn("chaos.gateway.request-timing-enabled -> chaos.web.request-timing-enabled", out.getvalue())
            self.assertIn("would change 1 file(s)", out.getvalue())
            self.assertEqual(original, config.read_text(encoding="utf-8"))

            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(0, mc.main([tmp]))
            self.assertEqual("chaos:\n  web:\n    request-timing-enabled: false\n", config.read_text(encoding="utf-8"))
            self.assertEqual(original, ignored.read_text(encoding="utf-8"))


def flatten(text: str) -> dict[str, str]:
    """Minimal block-YAML flattener for assertions (scalars only)."""
    root, _ = mc.parse_yaml_document(text.splitlines())
    mc.expand_dotted(root)
    out: dict[str, str] = {}

    def visit(node, prefix):
        for child in node.children:
            key = f"{prefix}.{mc.unquote(child.key)}" if prefix else mc.unquote(child.key)
            if child.children:
                visit(child, key)
            else:
                out[key] = mc.strip_comment(child.value)

    visit(root, "")
    return out


if __name__ == "__main__":
    unittest.main()
