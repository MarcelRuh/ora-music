"""Eingebettete und neben der Musik gespeicherte Titelbilder."""
import base64
import os
import stat
import struct

from mutagen.flac import Picture, error as FlacError

IMAGE_EXTENSIONS = ("jpg", "jpeg", "png", "webp")
IMAGE_MIME = {".jpg": "image/jpeg", ".png": "image/png", ".webp": "image/webp"}
MAX_IMAGE = 16 * 1024 * 1024


def image_extension(data):
    if data and len(data) <= MAX_IMAGE:
        if data.startswith(b"\xff\xd8\xff"):
            return ".jpg"
        if data.startswith(b"\x89PNG\r\n\x1a\n"):
            return ".png"
        if data.startswith(b"RIFF") and data[8:12] == b"WEBP":
            return ".webp"
    return None


def embedded_images(raw):
    tags = getattr(raw, "tags", None) or {}
    pictures = getattr(raw, "pictures", None) or []
    if hasattr(tags, "getall"):
        pictures = tags.getall("APIC")
    for picture in sorted(pictures, key=lambda p: p.type != 3):
        yield picture.data
    for data in tags.get("covr", []):
        if isinstance(data, bytes):
            yield data

    # yt-dlp schreibt bei Opus und Vorbis einen FLAC-Bildblock als Base64 in die Kommentare.
    # Ein defekter Bildblock darf weder den Titel noch weitere Bilder aus dem Scan werfen.
    for key in ("metadata_block_picture", "coverart"):
        for value in tags.get(key, []):
            if not isinstance(value, str) or len(value) > (MAX_IMAGE + 65536) * 4 // 3:
                continue
            try:
                data = base64.b64decode(value, validate=True)
                yield Picture(data).data if key == "metadata_block_picture" else data
            except (ValueError, FlacError, struct.error):
                continue


def sidecars(parent, names):
    """Pro Ordner einmal die verfügbaren Bilddateien erfassen, auch bei Großschreibung."""
    images = {}
    for name in names:
        stem, _, ext = name.rpartition(".")
        if stem and ext.lower() in IMAGE_EXTENSIONS:
            path = parent / name
            try:
                info = path.lstat()
            except OSError:
                stamp = f"/{name}/unreadable"
            else:
                if not stat.S_ISREG(info.st_mode) or info.st_size > MAX_IMAGE:
                    continue
                stamp = f"/{name}/{info.st_mtime_ns}/{info.st_size}"
            images.setdefault(stem.casefold(), {})[ext.lower()] = (path, stamp)

    def find(stem):
        variants = images.get(stem.casefold(), {})
        return [variants[e] for e in IMAGE_EXTENSIONS if e in variants]

    shared = find("cover") + find("folder") + find("front")

    def candidates(stem):
        choices = dict(find(stem) + shared)
        return tuple(choices), "".join(choices.values())

    return candidates


def read_image(raw, candidates):
    for image in embedded_images(raw):
        if image_extension(image):
            return image, False
    retry = False
    for sidecar in candidates:
        try:
            fd = os.open(sidecar, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
            with os.fdopen(fd, "rb") as f:
                info = os.fstat(fd)
                if stat.S_ISREG(info.st_mode) and info.st_size <= MAX_IMAGE:
                    data = f.read(MAX_IMAGE + 1)
                    if image_extension(data):
                        return data, retry
        except OSError:
            # Auch bei unverändertem Dateidatum erneut versuchen, z. B. nach einem NAS-Aussetzer.
            retry = True
    return None, retry


def cover_id(artwork):
    return "c_" + artwork.split(".")[0] if artwork else None
