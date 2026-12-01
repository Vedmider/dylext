from billing import charge


def test_charges_card():
    assert charge(1) == 1
