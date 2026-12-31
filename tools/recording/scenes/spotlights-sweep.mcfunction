# 配合 spotlights.mcfunction 使用，先让灯光和地形稳定，再执行本文件。
pdraw particle group warm program then move 7 0 0 55 ease ease_in_out then delay 55 then move -7 0 0 55 ease ease_in_out
pdraw particle group warmBulb program then move 7 0 0 55 ease ease_in_out then delay 55 then move -7 0 0 55 ease ease_in_out
pdraw particle group cool program then delay 10 then move -3.2 0 0 45 ease ease_in_out then delay 45 then move 3.2 0 0 45 ease ease_in_out
pdraw particle group coolBulb program then delay 10 then move -3.2 0 0 45 ease ease_in_out then delay 45 then move 3.2 0 0 45 ease ease_in_out
