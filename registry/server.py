"""Read-only pack API. Run: python registry/server.py --catalog <directory>."""
import argparse
import hashlib
import json
from pathlib import Path
from typing import Annotated, Literal

import semver
from fastapi import FastAPI, HTTPException, Path as PathParam, Query
from fastapi.responses import Response, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator, model_serializer, model_validator

ID_PATTERN = r"^[a-z0-9_-]+(\.[a-z0-9_-]+)+$"
ResourceId = Annotated[str, Field(min_length=3, max_length=128, pattern=ID_PATTERN)]
MAX_PACK = 32 * 1024 * 1024
# speech_to_text packs carry an upstream whisper.cpp GGML model (packtool/resource-format limit).
MAX_SPEECH_PACK = 192 * 1024 * 1024
# translation packs carry a CTranslate2 model and SentencePiece models (resource-format limit).
MAX_TRANSLATION_PACK = 256 * 1024 * 1024
MAX_KIND_SIZE = {"speech_to_text": MAX_SPEECH_PACK, "translation": MAX_TRANSLATION_PACK}
MAX_INDEX = 4 * 1024 * 1024


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Dependency(StrictModel):
    id: ResourceId
    version: str = Field(min_length=1, max_length=128)
    optional: bool = False


class Reference(StrictModel):
    id: ResourceId
    version: str = Field(min_length=5, max_length=128, pattern=r"^[0-9A-Za-z.+-]+$")


class Example(StrictModel):
    input: str | None = Field(default=None, min_length=1, max_length=64)
    output: str = Field(min_length=1, max_length=64)

    @model_serializer(mode="wrap")
    def omit_empty(self, handler):
        return {k: v for k, v in handler(self).items() if v is not None}


class StyleParts(StrictModel):
    layout: ResourceId
    transliteration: ResourceId | None = None
    dictionary: ResourceId | None = None
    secondary_dictionaries: list[ResourceId] = Field(default_factory=list, max_length=4)
    example: Example | None = None

    @model_serializer(mode="wrap")
    def omit_empty(self, handler):
        return {k: v for k, v in handler(self).items() if v not in (None, [])}


class WordListBase(StrictModel):
    extends: ResourceId


OPTIONAL_PACK_FIELDS = ("description", "script", "input_method", "dictionary")


class Pack(StrictModel):
    id: ResourceId
    version: str = Field(min_length=5, max_length=128)
    kind: Literal["keyboard_layout", "transliteration", "input_method", "dictionary", "emoji", "emoji_annotations", "kaomoji", "cldr_data", "theme", "speech_to_text", "translation"]
    name: str = Field(min_length=1, max_length=256)
    description: str | None = Field(default=None, min_length=1, max_length=200)
    languages: list[str] = Field(max_length=100)
    script: str | None = Field(default=None, pattern=r"^[A-Z][a-z]{3}$")
    dependencies: list[Dependency] = Field(max_length=64)
    size: int = Field(ge=1, le=MAX_TRANSLATION_PACK)
    sha256: str = Field(pattern=r"^[0-9a-f]{64}$")
    license: str = Field(min_length=1, max_length=1024)
    attribution: str = Field(max_length=65536)
    install: list[Reference] = Field(default_factory=list, max_length=64)
    input_method: StyleParts | None = None
    dictionary: WordListBase | None = None

    @model_serializer(mode="wrap")
    def omit_empty(self, handler):
        return {k: v for k, v in handler(self).items() if not (k in OPTIONAL_PACK_FIELDS and v is None)}

    @field_validator("version")
    @classmethod
    def valid_version(cls, value):
        semver.Version.parse(value)
        return value

    @model_validator(mode="after")
    def kind_size(self):
        if self.size > MAX_KIND_SIZE.get(self.kind, MAX_PACK):
            raise ValueError("pack exceeds its kind's size limit")
        if self.input_method is not None and self.kind != "input_method":
            raise ValueError("input_method belongs to input_method packs")
        if self.dictionary is not None and self.kind != "dictionary":
            raise ValueError("dictionary belongs to dictionary packs")
        return self


class Catalog(StrictModel):
    schema_version: Literal[1]
    packs: list[Pack] = Field(min_length=1, max_length=512)


class Installed(StrictModel):
    id: ResourceId
    version: str | None = Field(default=None, max_length=128)

    @field_validator("version")
    @classmethod
    def valid_version(cls, value):
        if value is not None:
            semver.Version.parse(value)
        return value


class UpdateRequest(StrictModel):
    resources: list[Installed] = Field(min_length=1, max_length=128)


class Update(StrictModel):
    id: ResourceId
    installed_version: str | None
    status: Literal["available", "update_available", "current", "newer_installed", "not_found"]
    pack: Pack | None


class Updates(StrictModel):
    results: list[Update]


class Listing(StrictModel):
    packs: list[Pack]
    total: int
    offset: int
    limit: int


def create_app(root: Path) -> FastAPI:
    root = root.resolve()
    app = FastAPI(title="Keyboard by Unsigned pack registry", version="1", description="Read-only metadata and standard pack ZIPs. SHA-256 integrity is not publisher authentication. No accounts, uploads, telemetry or signing.")

    @app.middleware("http")
    async def bounded_request(request, call_next):
        # Bound before JSON parsing; reject chunked bodies that cross the same limit.
        if request.method == "POST":
            body = bytearray()
            async for chunk in request.stream():
                body.extend(chunk)
                if len(body) > 65536:
                    return Response(status_code=413)
            request._body = bytes(body)
        return await call_next(request)

    def catalog():
        try:
            with (root / "catalog.json").open("rb") as stream:
                data = stream.read(MAX_INDEX + 1)
            if len(data) > MAX_INDEX:
                raise ValueError("oversized index")
            result = Catalog.model_validate_json(data)
            keys = [(p.id, p.version) for p in result.packs]
            if len(set(keys)) != len(keys):
                raise ValueError("duplicate resource version")
            return result.packs
        except (OSError, ValueError) as exc:
            raise HTTPException(503, "Registry catalog unavailable") from exc

    def latest(packs):
        chosen = {}
        for p in packs:
            version = semver.Version.parse(p.version)
            if version.prerelease is not None:
                continue  # prereleases are only available by explicit version
            if p.id not in chosen or version > semver.Version.parse(chosen[p.id].version):
                chosen[p.id] = p
        return chosen

    def find(resource_id, version=None):
        packs = catalog()
        found = next((p for p in packs if p.id == resource_id and p.version == version), None) if version else latest(packs).get(resource_id)
        if found is None:
            raise HTTPException(404, "Pack/version not found")
        return found

    def check(installed, packs):
        p = packs.get(installed.id)
        if p is None:
            status = "not_found"
        elif installed.version is None:
            status = "available"
        else:
            cmp = semver.Version.parse(p.version).compare(installed.version)
            status = "update_available" if cmp > 0 else "current" if cmp == 0 else "newer_installed"
        return Update(id=installed.id, installed_version=installed.version, status=status, pack=p)

    @app.get("/catalog.json")
    def static_catalog():
        try:
            with (root / "catalog.json").open("rb") as stream:
                data = stream.read(MAX_INDEX + 1)
            if len(data) > MAX_INDEX:
                raise ValueError("oversized index")
            Catalog.model_validate_json(data)
            return Response(content=data, media_type="application/json", headers={"Cache-Control": "no-cache"})
        except (OSError, ValueError) as exc:
            raise HTTPException(503, "Registry catalog unavailable") from exc

    @app.get("/catalog.json.sig")
    def static_catalog_signature():
        try:
            sig_path = root / "catalog.json.sig"
            if sig_path.is_symlink() or not sig_path.is_file():
                raise HTTPException(404, "Catalog signature not found")
            data = sig_path.read_bytes()
            if len(data) > 16384:
                raise ValueError("oversized signature")
            json.loads(data)
            return Response(content=data, media_type="application/json", headers={"Cache-Control": "no-cache"})
        except HTTPException:
            raise
        except (OSError, ValueError) as exc:
            raise HTTPException(503, "Catalog signature unavailable") from exc

    @app.get("/objects/{sha256}.zip")
    def static_object(sha256: str = PathParam(pattern=r"^[0-9a-f]{64}$")):
        pack = next((p for p in catalog() if p.sha256 == sha256), None)
        if pack is None:
            raise HTTPException(404, "Object not found")
        return download(pack.id, pack.version)

    @app.get("/v1/packs", response_model=Listing, response_model_exclude_defaults=False)
    def list_packs(q: str = Query(default="", max_length=128), kind: str | None = Query(default=None, max_length=32), language: str | None = Query(default=None, max_length=64), offset: int = Query(default=0, ge=0, le=512), limit: int = Query(default=100, ge=1, le=128)):
        packs = [p for _, p in sorted(latest(catalog()).items()) if (not kind or p.kind == kind) and (not language or language in p.languages) and q.casefold() in (p.id + " " + p.name + " " + " ".join(p.languages)).casefold()]
        return Listing(packs=packs[offset:offset+limit], total=len(packs), offset=offset, limit=limit)

    @app.get("/v1/packs/{resource_id}", response_model=Pack, responses={404:{"description":"Unknown id/version"},503:{"description":"Catalog unavailable"}})
    def detail(resource_id: str = PathParam(min_length=3, max_length=128, pattern=ID_PATTERN), version: str | None = Query(default=None, max_length=128)):
        return find(resource_id, version)

    @app.get("/v1/packs/{resource_id}/{version}/download", responses={200:{"content":{"application/zip":{}},"description":"Verified standard pack ZIP"},404:{"description":"Unknown id/version"},503:{"description":"Missing/corrupt object"}})
    def download(resource_id: str = PathParam(min_length=3, max_length=128, pattern=ID_PATTERN), version: str = PathParam(max_length=128)):
        pack = find(resource_id, version)
        try:
            target = root / "objects" / (pack.sha256 + ".zip")
            if target.is_symlink():
                raise ValueError("symlink refused")
            stream = target.open("rb")
        except (OSError, ValueError) as exc:
            raise HTTPException(503, "Pack object unavailable or corrupt") from exc
        try:
            # Verify the whole immutable object before sending a byte, without holding models in memory.
            digest, size = hashlib.sha256(), 0
            while chunk := stream.read(1 << 20):
                digest.update(chunk)
                size += len(chunk)
                if size > pack.size:
                    break
            if size != pack.size or digest.hexdigest() != pack.sha256:
                raise ValueError("integrity mismatch")
            stream.seek(0)
        except (OSError, ValueError) as exc:
            stream.close()
            raise HTTPException(503, "Pack object unavailable or corrupt") from exc

        def body():
            with stream:
                remaining = pack.size
                while remaining > 0 and (chunk := stream.read(min(1 << 20, remaining))):
                    remaining -= len(chunk)
                    yield chunk

        return StreamingResponse(body(), media_type="application/zip", headers={"Content-Length": str(pack.size), "ETag": '"' + pack.sha256 + '"', "Content-Disposition": f'attachment; filename="{pack.id}-{pack.version}.zip"'})

    @app.get("/v1/updates/{resource_id}", response_model=Update)
    def update_one(resource_id: str = PathParam(min_length=3, max_length=128, pattern=ID_PATTERN), version: str | None = Query(default=None, max_length=128)):
        try:
            installed = Installed(id=resource_id, version=version)
        except ValueError as exc:
            raise HTTPException(422, "Invalid installed version") from exc
        return check(installed, latest(catalog()))

    @app.post("/v1/updates", response_model=Updates, responses={413:{"description":"Body exceeds 64 KiB"}})
    def update_batch(request: UpdateRequest):
        packs = latest(catalog())
        return Updates(results=[check(item, packs) for item in request.resources])

    return app


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog", type=Path, required=True)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()
    import uvicorn
    uvicorn.run(create_app(args.catalog), host=args.host, port=args.port, access_log=False)
