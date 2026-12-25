# حساب دقيق: fractions و decimal
from fractions import Fraction
from decimal import Decimal

half = Fraction(1, 2)
third = Fraction(1, 3)
print("نصف + ثلث =", half + third)
print("ثلث × 3 =", third * 3)

price = Decimal("19.99")
tax = Decimal("0.15")
print("السعر مع الضريبة:", price * (1 + tax))
print("0.1 + 0.2 بدقة Decimal:", Decimal("0.1") + Decimal("0.2"))
