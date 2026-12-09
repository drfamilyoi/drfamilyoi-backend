import unittest

from check_hcm_certificate import read_result


NUMBER = "1234/CCHN-D-SYT-HCM"
HOLDER = "Trần Minh An"


def card(number=NUMBER, holder=HOLDER, status="Đang hoạt động"):
    return f'''<div class="card coso-chungchihanhngheduoc">
        <h5 class="card-title"><i></i>{holder}<br><span>{number}</span><span> - [date]</span></h5>
        <p><i class="fa fa-info-circle"></i><span>{status}</span></p></div>'''


def result(*cards, total=None):
    count = len(cards) if total is None else total
    page = f'<p title="Điều kiện lọc dữ liệu">"{NUMBER}" (<span>{count} kết quả</span>)</p>'
    return read_result(page + "".join(cards), NUMBER, HOLDER)


class MedinetTest(unittest.TestCase):
    def test_matches_exact_card_even_when_it_is_second(self):
        match = result(card("1" + NUMBER, "Người khác"), card())
        self.assertEqual((match["status"], match["holder"]), ("RECORD_MATCH", HOLDER))

    def test_does_not_mix_cards_or_ignore_accents(self):
        self.assertEqual(result(card("1" + NUMBER), card(holder="Trần Minh Ân"))["status"], "NEEDS_REVIEW")

    def test_inactive_and_missing_status(self):
        for status in ["Ngừng hoạt động", ""]:
            self.assertEqual(result(card(status=status))["status"], "NEEDS_REVIEW")

    def test_empty_duplicate_or_truncated_results(self):
        for outcome in [result(), result(card(), card()), result(card(), total=12)]:
            self.assertEqual(outcome["status"], "NEEDS_REVIEW")

    def test_unexpected_markup(self):
        with self.assertRaises(ValueError):
            result(total=1)
        with self.assertRaises(ValueError):
            read_result("<p>Service unavailable</p>", NUMBER, HOLDER)


if __name__ == "__main__":
    unittest.main()
