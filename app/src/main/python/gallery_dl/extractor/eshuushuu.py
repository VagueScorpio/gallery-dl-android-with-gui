# -*- coding: utf-8 -*-

# Copyright 2026 Mike Fährmann
#
# This program is free software; you can redistribute it and/or modify
# it under the terms of the GNU General Public License version 2 as
# published by the Free Software Foundation.

"""Extractors for https://e-shuushuu.net/"""

from .common import Extractor, Message
from .. import text, util
import collections

BASE_PATTERN = r"(?:https?://)?(?:www\.)?e\-shuushuu\.net"


class EshuushuuExtractor(Extractor):
    """Base class for eshuushuu extractors"""
    category = "eshuushuu"
    root = "https://e-shuushuu.net"
    archive_fmt = "{image_id}"
    useragent = util.USERAGENT_GALLERYDL
    request_interval = (0.5, 1.5)

    def items(self):
        for post in self.posts():
            post["extension"] = post.pop("ext")
            post["date"] = self.parse_datetime_iso(post["date_added"])

            if self.config("tags", True):
                tags = collections.defaultdict(list)
                for tag in post["tags"]:
                    tags[tag["type_name"].lower()].append(tag["title"])
                for type, values in tags.items():
                    post["tags_" + type] = values
            post["tags"] = [t["title"] for t in post["tags"]]

            yield Message.Directory, "", post
            yield Message.Url, post["url"], post

    def _pagination(self, url, init=False):
        params = text.parse_query(self.groups[0])
        params["page"] = text.parse_int(params.get("page"), 1)
        params["x-sveltekit-invalidated"] = "01"

        while True:
            data = self.request_json(url, params=params)

            if "nodes" not in data:
                self.log.debug(data)
                if "location" in data:
                    raise self.exc.AbortExtraction(
                        f"Redirect to '{data['location']}'")
                break

            for node in data["nodes"]:
                if node.get("type") == "data":
                    data = unpack(node["data"])

                    if init:
                        init = False
                        self.kwdict["search_tags"] = ", ".join(
                            c.get("name") or f"{c['key']}:{c['value']}"
                            for c in data["searchChips"])

                    yield from data["images"]
                    break

            try:
                if data["page"] * data["per_page"] >= data["total"]:
                    break
            except Exception as exc:
                self.log.traceback(exc)
                break

            params["page"] += 1


class EshuushuuPostExtractor(EshuushuuExtractor):
    subcategory = "post"
    pattern = BASE_PATTERN + r"/images/(\d+)"
    example = "https://e-shuushuu.net/images/12345"

    def posts(self):
        url = f"{self.root}/api/v1/images/{self.groups[0]}"
        return (self.request_json(url),)


class EshuushuuSearchExtractor(EshuushuuExtractor):
    subcategory = "search"
    directory_fmt = ("{category}", "{search_tags}")
    pattern = BASE_PATTERN + r"/search\?([^&#]+)"
    example = "https://e-shuushuu.net/search?tags=123"

    def posts(self):
        url = self.root + "/search/__data.json"
        return self._pagination(url, True)


class EshuushuuPopularExtractor(EshuushuuExtractor):
    subcategory = "popular"
    directory_fmt = ("{category}", "Popular")
    pattern = BASE_PATTERN + r"/images/top(?:\?([^&#]+))?"
    example = "https://e-shuushuu.net/images/top"

    def posts(self):
        url = self.root + "/images/top/__data.json"
        return self._pagination(url)


class EshuushuuRecommendedExtractor(EshuushuuExtractor):
    subcategory = "recommended"
    directory_fmt = ("{category}", "Recommended")
    pattern = BASE_PATTERN + r"/recommended(?:\?([^&#]+))?"
    example = "https://e-shuushuu.net/recommended"

    def posts(self):
        url = self.root + "/recommended/__data.json"
        return self._pagination(url)


def unpack(pack):
    def resolve(item):
        if item.__class__ is dict:
            if all(v.__class__ is int for v in item.values()):
                for key, value in item.items():
                    item[key] = (resolve(pack[value])
                                 if value >= 0 else None)
        elif item.__class__ is list:
            if all(v.__class__ is int for v in item):
                for idx, value in enumerate(item):
                    item[idx] = (resolve(pack[value])
                                 if value >= 0 else None)
        return item
    return resolve(pack[0])
