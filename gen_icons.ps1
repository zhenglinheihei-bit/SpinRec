Add-Type -AssemblyName System.Drawing
$src = [System.Drawing.Image]::FromFile("C:\Users\Lenovo\.qwenworkcn\workspace\mvchjacsmwbi6ez0\uploads\image_1792252141921_nzqjy54.jpg")
$res = "E:\GuitarLab\app\src\main\res"
$densities = @(@("mdpi",48),@("hdpi",72),@("xhdpi",96),@("xxhdpi",144),@("xxxhdpi",192))
foreach ($d in $densities) {
    $s = $d[1]
    $dir = Join-Path $res ("mipmap-" + $d[0])
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $bmp = New-Object System.Drawing.Bitmap($s, $s)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.Clear([System.Drawing.Color]::White)
    $g.DrawImage($src, 0, 0, $s, $s)
    $g.Dispose()
    $bmp.Save((Join-Path $dir "ic_launcher.png"), [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    $fg = ($s * 108) / 48
    $bmp2 = New-Object System.Drawing.Bitmap($fg, $fg)
    $g2 = [System.Drawing.Graphics]::FromImage($bmp2)
    $g2.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g2.Clear([System.Drawing.Color]::Transparent)
    $inner = $fg * 0.66
    $off = ($fg - $inner) / 2
    $g2.DrawImage($src, $off, $off, $inner, $inner)
    $g2.Dispose()
    $bmp2.Save((Join-Path $dir "ic_launcher_fg.png"), [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp2.Dispose()
}
$nodpi = Join-Path $res "drawable-nodpi"
New-Item -ItemType Directory -Force -Path $nodpi | Out-Null
$bmp3 = New-Object System.Drawing.Bitmap(512, 512)
$g3 = [System.Drawing.Graphics]::FromImage($bmp3)
$g3.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
$g3.DrawImage($src, 0, 0, 512, 512)
$g3.Dispose()
$bmp3.Save((Join-Path $nodpi "splash_logo.png"), [System.Drawing.Imaging.ImageFormat]::Png)
$bmp3.Dispose()
$src.Dispose()
Write-Output "ICONS_OK"
