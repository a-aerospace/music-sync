#include <windows.h>
#include <PortableDeviceApi.h>
#include <PortableDevice.h>
#include <wrl/client.h>
#include <memory>
#include <string>
#include <vector>
#include <map>
using namespace Microsoft::WRL;
using namespace std;
void check(HRESULT hr){ if(FAILED(hr)) throw hr; }
#define API extern "C" __declspec(dllexport) HRESULT
#define ERRORS catch(HRESULT h){return h;}catch(...){return E_FAIL;}
template<class T> ComPtr<T> makeCom(REFCLSID cls){
    ComPtr<T> v;
    check(CoCreateInstance(cls,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&v)));
    return v;
}
struct Text {
    PWSTR p=nullptr;
    ~Text(){CoTaskMemFree(p);}
};
struct Session {
    ComPtr<IPortableDevice> device;
    ComPtr<IPortableDeviceContent> content;
    ComPtr<IPortableDeviceProperties> props;
    ComPtr<IPortableDeviceKeyCollection> keys;
    wstring root;
    map<pair<wstring,wstring>,wstring> folders;

    vector<wstring> children(const wstring& parent){
        ComPtr<IEnumPortableDeviceObjectIDs> it;
        check(content->EnumObjects(0,parent.c_str(),nullptr,&it));
        vector<wstring> ids;
        for(;;){
            Text id; ULONG n=0;
            check(it->Next(1,&id.p,&n));
            if(!n) break;
            ids.emplace_back(id.p);
        }
        return ids;
    }
    wstring find(const wstring& parent,const wchar_t* name,ULONGLONG* size=nullptr){
        for(auto& id:children(parent)){
            ComPtr<IPortableDeviceValues> v;
            check(props->GetValues(id.c_str(),keys.Get(),&v));
            Text filename,display;
            if(FAILED(v->GetStringValue(WPD_OBJECT_ORIGINAL_FILE_NAME,&filename.p)))
                check(v->GetStringValue(WPD_OBJECT_NAME,&display.p));
            if(_wcsicmp(name,filename.p?filename.p:display.p)) continue;
            if(size) check(v->GetUnsignedLargeIntegerValue(WPD_OBJECT_SIZE,size));
            return id;
        }
        return L"";
    }
    ComPtr<IPortableDeviceValues> values(const wstring& parent,const wchar_t* name,bool folder){
        auto v=makeCom<IPortableDeviceValues>(CLSID_PortableDeviceValues);
        check(v->SetStringValue(WPD_OBJECT_PARENT_ID,parent.c_str()));
        check(v->SetStringValue(WPD_OBJECT_NAME,name));
        check(v->SetStringValue(WPD_OBJECT_ORIGINAL_FILE_NAME,name));
        check(v->SetGuidValue(WPD_OBJECT_CONTENT_TYPE,folder?WPD_CONTENT_TYPE_FOLDER:WPD_CONTENT_TYPE_AUDIO));
        check(v->SetGuidValue(WPD_OBJECT_FORMAT,folder?WPD_OBJECT_FORMAT_PROPERTIES_ONLY:(wcslen(name)>=4 && !_wcsicmp(name+wcslen(name)-4,L".mp3")?WPD_OBJECT_FORMAT_MP3:WPD_OBJECT_FORMAT_M4A)));
        return v;
    }
    wstring folder(const wstring& parent,const wchar_t* name){
        auto& id=folders[{parent,name}];
        if(!id.empty()) return id;
        id=find(parent,name);
        if(id.empty()){
            Text created;
            check(content->CreateObjectWithPropertiesOnly(values(parent,name,true).Get(),&created.p));
            id=created.p;
        }
        return id;
    }
};
API ConnectPhone(const wchar_t* path,Session** result) try {
    const wchar_t* id=wcsstr(path,LR"(\\?\)");
    if(!id) return E_INVALIDARG;
    auto s=make_unique<Session>();
    s->device=makeCom<IPortableDevice>(CLSID_PortableDeviceFTM);
    auto client=makeCom<IPortableDeviceValues>(CLSID_PortableDeviceValues);
    check(client->SetStringValue(WPD_CLIENT_NAME,L"Music Sync"));
    check(client->SetUnsignedIntegerValue(WPD_CLIENT_SECURITY_QUALITY_OF_SERVICE,SECURITY_IMPERSONATION));
    check(s->device->Open(id,client.Get()));
    check(s->device->Content(&s->content));
    check(s->content->Properties(&s->props));
    s->keys=makeCom<IPortableDeviceKeyCollection>(CLSID_PortableDeviceKeyCollection);
    for(auto key:{WPD_OBJECT_NAME,WPD_OBJECT_ORIGINAL_FILE_NAME,WPD_OBJECT_SIZE}) check(s->keys->Add(key));
    for(auto& drive:s->children(WPD_DEVICE_OBJECT_ID)){
        s->root=s->find(drive,L"Music");
        if(!s->root.empty()){ *result=s.release(); return S_OK; }
    }
    return S_FALSE;
} ERRORS
API ClosePhone(Session* s){delete s;return S_OK;}
API Song(Session* s,const wchar_t* artist,const wchar_t* album,const wchar_t* name,
         ULONGLONG length,const wchar_t* path) try {
    auto parent=s->folder(s->folder(s->folder(s->root,L"Apple Purchases"),artist),album);
    ULONGLONG actual=0;
    if(!s->find(parent,name,&actual).empty()) return actual==length?1:2;
    if(!path) return S_OK;
    FILE* f=nullptr;
    if(_wfopen_s(&f,path,L"rb")) return E_FAIL;
    unique_ptr<FILE,decltype(&fclose)> file(f,fclose);
    auto v=s->values(parent,name,false);
    check(v->SetUnsignedLargeIntegerValue(WPD_OBJECT_SIZE,length));
    ComPtr<IStream> stream;
    DWORD optimal=0;
    check(s->content->CreateObjectWithPropertiesAndData(v.Get(),&stream,&optimal,nullptr));
    vector<BYTE> buffer(optimal && optimal<=1048576?optimal:65536);
    ULONGLONG sent=0;
    try {
        while(size_t n=fread(buffer.data(),1,buffer.size(),f)){
            ULONG written=0;
            check(stream->Write(buffer.data(),(ULONG)n,&written));
            if(written!=n) throw STG_E_WRITEFAULT;
            sent+=written;
        }
        if(ferror(f)||sent!=length) throw STG_E_READFAULT;
        check(stream->Commit(STGC_DEFAULT));
    } catch(...){stream->Revert();throw;}
    stream.Reset();
    if(s->find(parent,name,&actual).empty()||actual!=length) return STG_E_WRITEFAULT;
    return S_OK;
} ERRORS

