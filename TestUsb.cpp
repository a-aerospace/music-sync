#include "Usb.cpp"
#include <filesystem>
int wmain(int argc,wchar_t** argv) try {
    if(argc!=3) return 1;
    check(CoInitializeEx(nullptr,COINIT_APARTMENTTHREADED));
    Session* s=nullptr;
    if(ConnectPhone(argv[1],&s)!=0) return 2;
    auto name=L"MusicSync-Test-826f0c4e.m4a";
    auto album=L"The Dark Side of the Moon (50th Annivers";
    auto artist=L"Pink Floyd";
    auto n=filesystem::file_size(argv[2]);
    auto parent=s->folder(s->folder(s->folder(s->root,L"Apple Purchases"),artist),album);
    if(!s->find(parent,name).empty()) return 3;
    auto hr=Song(s,artist,album,name,n,argv[2]);
    printf("write and size verification: %08x\n",(unsigned)hr);
    auto id=s->find(parent,name);
    if(id.empty()) return 4;
    auto ids=makeCom<IPortableDevicePropVariantCollection>(CLSID_PortableDevicePropVariantCollection);
    PROPVARIANT v={}; v.vt=VT_LPWSTR; v.pwszVal=const_cast<LPWSTR>(id.c_str());
    check(ids->Add(&v));
    check(s->content->Delete(PORTABLE_DEVICE_DELETE_NO_RECURSION,ids.Get(),nullptr));
    if(!s->find(parent,name).empty()) return 5;
    puts("Test copy removed");
    ClosePhone(s);
    return hr!=S_OK;
} catch(HRESULT hr){printf("Error %08x\n",(unsigned)hr);return 6;}
