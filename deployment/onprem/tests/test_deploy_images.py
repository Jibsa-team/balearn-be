"""Offline tests for release discovery and verified Docker image loading."""

import hashlib
from http.client import HTTPMessage
import importlib.util
from io import BytesIO
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError


spec = importlib.util.spec_from_file_location(
    "deploy_images", Path(__file__).resolve().parents[1] / "deploy-images.py"
)
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

REPO = "Jibsa-team/balearn-be"
SHA = "a" * 40
TAG = f"production-{SHA}"
PATH = f"/{REPO}/releases/download/{TAG}/image.tar.gz"
URL = f"https://github.com{PATH}"
API = f"https://api.github.com/repos/{REPO}/releases/tags/{TAG}"
DATA = b"test archive"
DIGEST = "sha256:" + hashlib.sha256(DATA).hexdigest()
LINK = f'<a href="{PATH}">image.tar.gz</a>'
COPY = f'<clipboard-copy aria-label="Copy to clipboard digest for image.tar.gz" value="{DIGEST}"></clipboard-copy>'


def api_error(code, remaining=None):
    headers = HTTPMessage()
    if remaining is not None:
        headers["x-ratelimit-remaining"] = remaining
    return HTTPError(API, code, "test", headers, None)


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.git = self.enterContext(patch.object(deploy.subprocess, "check_output"))
        self.git.return_value = f"{SHA}\trefs/heads/develop-2026\n"
        self.open = self.enterContext(patch.object(deploy, "urlopen"))

    def test_rest_release(self):
        asset = dict(name="image.tar.gz", state="uploaded", browser_download_url=URL,
                     size=len(DATA), digest=DIGEST)
        release = dict(tag_name=TAG, draft=False, assets=[asset])
        self.open.return_value = BytesIO(json.dumps(release).encode())
        self.assertEqual(deploy.latest_image("balearn-be"), (SHA, asset))
        self.git.assert_called_once_with(
            ["git", "ls-remote", "--exit-code", f"https://github.com/{REPO}.git",
             "refs/heads/develop-2026"], text=True, timeout=20
        )
        self.open.assert_called_once()
        self.assertEqual(self.open.call_args.args[0].full_url, API)

    def test_invalid_head(self):
        for head in ("", "bad refs/heads/develop-2026", f"{SHA} refs/heads/main"):
            with self.subTest(head=head):
                self.git.return_value = head
                with self.assertRaises(ValueError):
                    deploy.latest_image("balearn-be")
        self.open.assert_not_called()

    def test_missing_release(self):
        self.open.side_effect = api_error(404)
        self.assertEqual(deploy.latest_image("balearn-be"), (SHA, None))
        self.open.assert_called_once()

    def test_rate_limit_with_lowercase_header(self):
        html = (LINK + COPY + COPY.replace("image.tar.gz", "other")).encode()
        for _ in range(2):
            self.open.side_effect = [api_error(403, "0"), BytesIO(html)]
            self.assertEqual(deploy.latest_image("balearn-be"), (
                SHA, {"browser_download_url": URL, "digest": DIGEST}
            ))
            self.assertEqual(self.open.call_args.args[0].full_url,
                             f"https://github.com/{REPO}/releases/expanded_assets/{TAG}")

    def test_invalid_public_metadata(self):
        for case, html in {
            "missing link": COPY,
            "wrong tag": LINK.replace(TAG, "other") + COPY,
            "no digest": LINK,
            "duplicate": LINK + COPY * 2,
            "malformed": LINK + COPY.replace(DIGEST, "sha256:bad"),
            "truncated duplicate": LINK + COPY + " " * 1024**2 + COPY,
        }.items():
            with self.subTest(case=case):
                self.open.side_effect = [api_error(403, "0"), BytesIO(html.encode())]
                with self.assertRaises(ValueError):
                    deploy.latest_image("balearn-be")

    def test_missing_public_release(self):
        self.open.side_effect = [api_error(403, "0"), api_error(404)]
        self.assertEqual(deploy.latest_image("balearn-be"), (SHA, None))

    def test_other_http_errors_propagate(self):
        for code, remaining in [(403, "1"), (403, None), (500, "0")]:
            with self.subTest(code=code, remaining=remaining):
                error = api_error(code, remaining)
                self.open.side_effect = [error]
                with self.assertRaises(HTTPError) as raised:
                    deploy.latest_image("balearn-be")
                self.assertIs(raised.exception, error)


class ImageTests(unittest.TestCase):
    def setUp(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        self.enterContext(patch.object(deploy, "STATE", directory))
        disk = self.enterContext(patch.object(deploy.shutil, "disk_usage"))
        disk.return_value.free = 4 * 1024**3
        self.open = self.enterContext(patch.object(deploy, "urlopen"))
        self.run = self.enterContext(patch.object(deploy.subprocess, "run"))
        self.docker = self.enterContext(patch.object(deploy, "docker"))

    def load(self, **metadata):
        self.open.return_value = BytesIO(DATA)
        deploy.load_image({"browser_download_url": URL, "digest": DIGEST, **metadata}, "test-image")

    def test_verified_content_with_and_without_size(self):
        def check_archive(command, *, stdin, **kwargs):
            self.assertEqual(command, ["docker", "load"])
            self.assertEqual(stdin.read(), DATA)

        self.run.side_effect = check_archive
        for metadata in ({}, {"size": None}, {"size": len(DATA)}):
            with self.subTest(metadata=metadata):
                self.run.reset_mock()
                self.docker.reset_mock()
                self.load(**metadata)
                self.run.assert_called_once()
                self.docker.assert_called_once_with("image", "inspect", "test-image")

    def test_reject_wrong_digest_or_size_before_docker(self):
        for metadata in ({"size": None, "digest": "sha256:" + "0" * 64},
                         {"size": 0}, {"size": len(DATA) - 1}, {"size": len(DATA) + 1}):
            with self.subTest(metadata=metadata), self.assertRaises(ValueError):
                self.load(**metadata)
        self.run.assert_not_called()
        self.docker.assert_not_called()

    def test_unknown_size_limit(self):
        self.assertEqual(deploy.MAX_IMAGE_BYTES, 1024**3)
        with patch.object(deploy, "MAX_IMAGE_BYTES", len(DATA) - 1):
            with self.assertRaisesRegex(ValueError, "download size"):
                self.load(size=None)
        self.run.assert_not_called()
        self.docker.assert_not_called()
