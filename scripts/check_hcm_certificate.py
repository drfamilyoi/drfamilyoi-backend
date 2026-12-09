# /// script
# requires-python = ">=3.10"
# dependencies = ["lxml>=5,<7"]
# ///
"""Read one pharmacist record using Medinet's public CCHN-DƯỢC search.

    uv run scripts/check_hcm_certificate.py NUMBER "Tên trên chứng chỉ"

With Python 3.10+ and lxml installed, use python in place of uv run.
"""

import argparse
import json
import re
import unicodedata
from http.client import HTTPException
from urllib.request import Request, urlopen

from lxml import etree, html


ENDPOINT = "https://tracuu.medinet.org.vn/chungchihanhngheduoc"
PAGE_SIZE = 10


def tidy(text):
    return " ".join(unicodedata.normalize("NFC", text).split())


def read_result(markup, number, holder):
    page = html.fragment_fromstring(markup, create_parent="div")
    summary = page.xpath('.//p[@title="Điều kiện lọc dữ liệu"]')
    if len(summary) != 1:
        raise ValueError("Unrecognised Medinet search response")
    count = re.search(r'"([^"]+)"\s*\(\s*(\d+) kết quả\b', tidy(summary[0].text_content()))
    if not count or count[1] != number:
        raise ValueError("Missing or inconsistent search summary")
    total = int(count[2])
    if total > PAGE_SIZE:
        return {"status": "NEEDS_REVIEW", "reason": "Search returned more than one page"}
    cards = page.find_class("coso-chungchihanhngheduoc")
    if len(cards) != total:
        raise ValueError("Incomplete Medinet result page")

    matches = []
    for card in cards:
        titles = card.find_class("card-title")
        if len(titles) != 1:
            raise ValueError("Missing pharmacist card title")
        title = titles[0]
        numbers = title.xpath("./span[1]")
        if not numbers:
            raise ValueError("Missing certificate number")
        listed_number = tidy(numbers[0].text_content())
        if listed_number.upper() != number:
            continue
        name = tidy(" ".join(title.xpath("./text()")))
        status = card.xpath('.//i[contains(concat(" ", normalize-space(@class), " "),'
                            ' " fa-info-circle ")]/following-sibling::span[1]')
        matches.append({"holder": name, "certificate": listed_number,
                        "listed_status": tidy(status[0].text_content()) if len(status) == 1 else ""})

    if len(matches) != 1:
        return {"status": "NEEDS_REVIEW",
                "reason": "Duplicate certificate number" if matches else "No exact number found"}
    record = matches[0]
    if tidy(holder).casefold() != record["holder"].casefold():
        return {"status": "NEEDS_REVIEW", "reason": "Holder name differs", **record}
    if record["listed_status"].casefold() != "đang hoạt động":
        return {"status": "NEEDS_REVIEW", "reason": "Review the listed status", **record}
    return {"status": "RECORD_MATCH", **record}


def lookup(number, holder):
    payload = {"key_word": number, "checked": 1, "page": 1, "results_per_page": PAGE_SIZE}
    request = Request(ENDPOINT, data=json.dumps(payload).encode(),
                      headers={"Content-Type": "application/json", "Accept": "text/html"})
    with urlopen(request, timeout=8) as response:
        if response.headers.get_content_type() != "text/html":
            raise ValueError("Expected a Medinet result page")
        markup = response.read(256_001)
        if len(markup) > 256_000:
            raise ValueError("Unexpectedly large result page")
    return read_result(markup.decode("utf-8"), number, holder)


def main():
    parser = argparse.ArgumentParser(description="Look up one HCMC pharmacist certificate.")
    parser.add_argument("number")
    parser.add_argument("holder")
    args = parser.parse_args()
    number = args.number.strip().upper()
    if not re.fullmatch(r"[0-9]{1,6}/[A-ZĐ0-9-]{3,32}", number) or not tidy(args.holder):
        parser.error("Supply the full certificate number and holder name.")
    try:
        result = lookup(number, args.holder)
    except (OSError, HTTPException, ValueError, etree.LxmlError) as exc:
        result = {"status": "LOOKUP_UNAVAILABLE", "reason": str(exc)}
    print(json.dumps(result, ensure_ascii=False))
    return {"RECORD_MATCH": 0, "NEEDS_REVIEW": 1, "LOOKUP_UNAVAILABLE": 2}[result["status"]]


if __name__ == "__main__":
    raise SystemExit(main())
