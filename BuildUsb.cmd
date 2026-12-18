@echo off
call "C:\Program Files (x86)\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat" >nul
cl /nologo /O1 /MT /EHsc /LD Usb.cpp /link /out:MusicUsb.dll PortableDeviceGuids.lib ole32.lib
