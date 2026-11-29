from pathlib import Path

from PIL import Image, ImageDraw

# Original geometric landscape used when the teacher's target is unavailable.
image = Image.new("RGB", (256, 256), "#8ac9db")
draw = ImageDraw.Draw(image)
draw.ellipse((177, 26, 222, 71), fill="#ffe093")
draw.polygon([(0, 169), (78, 57), (156, 161), (205, 91), (255, 156), (255, 205), (0, 205)], fill="#57768f")
draw.polygon([(47, 101), (78, 57), (109, 98), (88, 91), (79, 105), (68, 92)], fill="#e6f2ef")
draw.polygon([(182, 122), (205, 91), (228, 122), (209, 116), (201, 124)], fill="#d0e5e5")
draw.polygon([(0, 178), (59, 139), (145, 190), (205, 153), (255, 177), (255, 255), (0, 255)], fill="#245e5c")
draw.polygon([(0, 216), (81, 188), (175, 212), (255, 193), (255, 255), (0, 255)], fill="#376f59")
draw.polygon([(87, 255), (132, 223), (170, 211), (143, 227), (137, 255)], fill="#a9d5d4")
image.save(Path(__file__).with_name("target.png"))
