# -*- coding: utf-8 -*-

# Copyright 2016-2026 Mike Fährmann
#
# This program is free software; you can redistribute it and/or modify
# it under the terms of the GNU General Public License version 2 as
# published by the Free Software Foundation.

"""Extractors for https://members.luscious.net/"""

from .common import Extractor, Message
from .. import text


class LusciousExtractor(Extractor):
    """Base class for luscious extractors"""
    category = "luscious"
    cookies_domain = ".luscious.net"
    root = "https://members.luscious.net"


class LusciousAlbumExtractor(LusciousExtractor):
    """Extractor for image albums from luscious.net"""
    subcategory = "album"
    filename_fmt = "{category}_{album[id]}_{num:>03}.{extension}"
    directory_fmt = ("{category}", "{album[id]} {album[title]}")
    archive_fmt = "{album[id]}_{id}"
    pattern = (r"(?:https?://)?(?:www\.|members\.)?luscious\.net"
               r"/(?:albums|pictures/(?:c/[^/?#]+/)?album)/(?:[^/?#]*_)?(\d+)")
    example = "https://luscious.net/albums/TITLE_12345/"

    def _init(self):
        self.album_id = self.groups[0]
        self.gif = self.config("gif", False)

    def items(self):
        album = self.metadata()

        if album.get("number_of_pictures", 0) > 1000:
            for c in self.cookies:
                if c.domain == ".luscious.net" and c.value and \
                        c.name.startswith("sessionid-"):
                    break
            else:
                self.log.warning("Guest users can only access the first 1000 "
                                 "files of an album. Provide authenticated "
                                 "cookies to be able to download all %s files",
                                 album["number_of_pictures"])

        yield Message.Directory, "", {"album": album}
        for num, image in enumerate(self.images(), 1):
            image["num"] = num
            image["album"] = album

            try:
                image["thumbnail"] = image.pop("thumbnails")[0]["url"]
            except LookupError:
                image["thumbnail"] = ""

            image["tags"] = [item["text"] for item in image["tags"]]
            image["date"] = self.parse_timestamp(image["created"])
            image["id"] = text.parse_int(image["id"])

            url = ((image["url_to_original"] or image["url_to_video"]
                    if self.gif else
                    image["url_to_video"] or image["url_to_original"]) or
                   image["thumbnail"])

            yield Message.Url, url, text.nameext_from_url(url, image)

    def metadata(self):
        url = f"{self.root}/api/v1/album/get?id={self.album_id}"
        album = self.request_json(url, notfound="album")

        album["audiences"] = [item["title"] for item in album["audiences"]]
        album["genres"] = [item["title"] for item in album["genres"]]
        album["tags"] = [item["text"] for item in album["tags"]]

        album["cover"] = album["cover"]["url"]
        album["content"] = album["content"]["title"]
        album["language"] = album["language"]["title"].partition(" ")[0]
        album["created_by"] = album["created_by"]["display_name"]

        album["id"] = text.parse_int(album["id"])
        album["date"] = self.parse_timestamp(album["created"])

        return album

    def images(self):
        url = self.root + "/api/v1/picture/list_in_album"
        body = {
            "display": "position",
            "filters": [{
                "name" : "album_id",
                "value": self.album_id,
            }],
            "items_per_page": "50",
            "page": 1,
        }

        while True:
            data = self.request_json(url, method="POST", json=body)
            yield from data["items"]

            if not data["info"]["has_next_page"]:
                break
            body["page"] += 1


class LusciousSearchExtractor(LusciousExtractor):
    """Extractor for album searches on luscious.net"""
    subcategory = "search"
    pattern = (r"(?:https?://)?(?:www\.|members\.)?luscious\.net"
               r"/albums/list(?:/([^?#]+))?/?(?:\?([^#]+))?")
    example = "https://luscious.net/albums/list/?tagged=TAG"

    def items(self):
        path, qs = self.groups

        query = {}
        if path:
            key = None
            key_map = {
                "languages": "language_ids",
                "audiences": "audience_ids",
            }
            for item in path.split("/"):
                if key is None:
                    key = key_map.get(item, item)
                else:
                    query[key] = text.unquote(item)
                    key = None
        if qs:
            query.update(text.parse_query(qs))

        display = query.pop("display", "date_newest")
        page = query.pop("page", None)

        url = self.root + "/api/v1/album/list"
        body = {
            "display": display,
            "filters": [{"name": n, "value": v} for n, v in query.items()],
            "items_per_page": "30",
            "page": text.parse_int(page, 1),
        }

        while True:
            data = self.request_json(url, method="POST", json=body)

            for album in data["items"]:
                album["url"] = self.root + album["url"]
                album["_extractor"] = LusciousAlbumExtractor
                yield Message.Queue, album["url"], album

            if not data["info"]["has_next_page"]:
                break
            body["page"] += 1
