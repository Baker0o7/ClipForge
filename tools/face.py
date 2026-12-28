"""Draws a plain cartoon face for the reframe test, so that no photo of a person is needed."""
import sys

from PIL import Image, ImageDraw, ImageFilter

size = 520
image = Image.new("RGB", (size, size), (51, 85, 119))
draw = ImageDraw.Draw(image)
draw.ellipse((95, 30, 425, 330), fill=(45, 30, 22))  # hair
draw.ellipse((120, 80, 400, 470), fill=(224, 172, 135))  # head
draw.chord((115, 55, 405, 250), 180, 360, fill=(45, 30, 22))  # fringe
for x in (195, 325):
    draw.arc((x - 45, 195, x + 45, 240), 200, 340, fill=(60, 40, 30), width=10)  # brow
    draw.ellipse((x - 30, 230, x + 30, 262), fill=(250, 250, 250))
    draw.ellipse((x - 13, 232, x + 13, 260), fill=(40, 25, 20))
draw.polygon([(260, 250), (232, 345), (285, 345)], fill=(205, 148, 112))  # nose
draw.chord((200, 345, 320, 420), 0, 180, fill=(150, 60, 60))  # mouth
image.filter(ImageFilter.GaussianBlur(2)).save(sys.argv[1])
